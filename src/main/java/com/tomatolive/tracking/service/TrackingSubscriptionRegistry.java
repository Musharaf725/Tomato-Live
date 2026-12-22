package com.tomatolive.tracking.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.tomatolive.tracking.api.TrackingEventPayloads;

@Component
public class TrackingSubscriptionRegistry {

	private static final long LOCATION_THROTTLE_NANOS = 1_000_000_000L;

	private final long timeoutMillis;
	private final ConcurrentHashMap<UUID, OrderSubscriptions> subscriptionsByOrder = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<UUID, Set<UUID>> ordersByRider = new ConcurrentHashMap<>();

	public TrackingSubscriptionRegistry(
			@Value("${app.tracking.sse-timeout-ms:1800000}") long timeoutMillis) {
		if (timeoutMillis <= 0) {
			throw new IllegalArgumentException("SSE_TIMEOUT_MS must be positive");
		}
		this.timeoutMillis = timeoutMillis;
	}

	public SseEmitter subscribe(UUID orderId, Supplier<InitialSnapshot> initialSnapshotSupplier) {
		SseEmitter emitter = new SseEmitter(timeoutMillis);
		OrderSubscriptions orderSubscriptions = subscriptionsByOrder.computeIfAbsent(
				orderId, ignored -> new OrderSubscriptions());
		Subscription subscription = new Subscription(orderId, emitter);
		synchronized (orderSubscriptions) {
			orderSubscriptions.listeners.add(subscription);
		}
		emitter.onCompletion(() -> remove(subscription));
		emitter.onTimeout(() -> {
			remove(subscription);
			emitter.complete();
		});
		emitter.onError(ignored -> remove(subscription));

		try {
			synchronized (orderSubscriptions) {
				InitialSnapshot initial = initialSnapshotSupplier.get();
				changeRider(orderId, orderSubscriptions, initial.riderId());
				subscription.lastEtaSeconds = initial.etaSeconds();
				send(subscription, "snapshot", initial.payload());
			}
		} catch (RuntimeException exception) {
			remove(subscription);
			throw exception;
		}
		return emitter;
	}

	public boolean hasSubscribers(UUID orderId) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(orderId);
		if (listeners == null) {
			return false;
		}
		synchronized (listeners) {
			return !listeners.listeners.isEmpty();
		}
	}

	public Set<UUID> subscribedOrders(UUID riderId) {
		Set<UUID> orders = ordersByRider.get(riderId);
		return orders == null ? Set.of() : Set.copyOf(orders);
	}

	public boolean acquireLocationSlot(UUID orderId) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(orderId);
		if (listeners == null) {
			return false;
		}
		synchronized (listeners) {
			if (listeners.listeners.isEmpty()) {
				return false;
			}
			long now = System.nanoTime();
			if (listeners.lastLocationNanos != 0
					&& now - listeners.lastLocationNanos < LOCATION_THROTTLE_NANOS) {
				return false;
			}
			listeners.lastLocationNanos = now;
			return true;
		}
	}

	public void publishStatus(
			UUID orderId, String status, java.time.Instant at, Integer etaSeconds) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(orderId);
		if (listeners == null) {
			return;
		}
		synchronized (listeners) {
			for (Subscription subscription : List.copyOf(listeners.listeners)) {
				send(subscription, "status", new TrackingEventPayloads.Status(orderId, status, at));
				if ("DELIVERED".equals(status) || "CANCELLED".equals(status)) {
					subscription.emitter.complete();
					remove(subscription);
				} else {
					sendEtaIfChanged(subscription, etaSeconds, at);
				}
			}
		}
	}

	public void updateRider(UUID orderId, UUID riderId) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(orderId);
		if (listeners != null) {
			synchronized (listeners) {
				changeRider(orderId, listeners, riderId);
			}
		}
	}

	public void publishAssignment(
			UUID orderId, UUID riderId, Double lat, Double lng, Integer etaSeconds, java.time.Instant at) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(orderId);
		if (listeners == null) {
			return;
		}
		synchronized (listeners) {
			changeRider(orderId, listeners, riderId);
			boolean hasLocation = riderId != null && lat != null && lng != null;
			long now = System.nanoTime();
			boolean publishLocation = hasLocation
					&& (listeners.lastLocationNanos == 0
							|| now - listeners.lastLocationNanos >= LOCATION_THROTTLE_NANOS);
			if (publishLocation) {
				listeners.lastLocationNanos = now;
			}
			for (Subscription subscription : List.copyOf(listeners.listeners)) {
				if (publishLocation) {
					send(subscription, "location", new TrackingEventPayloads.Location(
							orderId, riderId, lat, lng, etaSeconds, at));
				}
				sendEtaIfChanged(subscription, etaSeconds, at);
			}
		}
	}

	public void publishLocation(
			UUID orderId, UUID riderId, double lat, double lng, Integer etaSeconds, java.time.Instant at) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(orderId);
		if (listeners == null) {
			return;
		}
		synchronized (listeners) {
			if (!riderId.equals(listeners.riderId)) {
				changeRider(orderId, listeners, riderId);
			}
			for (Subscription subscription : List.copyOf(listeners.listeners)) {
				send(subscription, "location",
						new TrackingEventPayloads.Location(orderId, riderId, lat, lng, etaSeconds, at));
				sendEtaIfChanged(subscription, etaSeconds, at);
			}
		}
	}

	@org.springframework.scheduling.annotation.Scheduled(
			fixedRateString = "${app.tracking.heartbeat-interval-ms:15000}")
	public void sendHeartbeats() {
		for (OrderSubscriptions listeners : subscriptionsByOrder.values()) {
			synchronized (listeners) {
				for (Subscription subscription : List.copyOf(listeners.listeners)) {
					try {
						subscription.emitter.send(SseEmitter.event().comment("heartbeat"));
					} catch (IOException | IllegalStateException exception) {
						remove(subscription);
					}
				}
			}
		}
	}

	public int subscriberCount(UUID orderId) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(orderId);
		if (listeners == null) {
			return 0;
		}
		synchronized (listeners) {
			return listeners.listeners.size();
		}
	}

	private void sendEtaIfChanged(Subscription subscription, Integer etaSeconds, java.time.Instant at) {
		if (!java.util.Objects.equals(subscription.lastEtaSeconds, etaSeconds)) {
			send(subscription, "eta", new TrackingEventPayloads.Eta(subscription.orderId, etaSeconds, at));
			subscription.lastEtaSeconds = etaSeconds;
		}
	}

	private void send(Subscription subscription, String name, Object data) {
		long eventId = subscription.sequence.incrementAndGet();
		try {
			subscription.emitter.send(SseEmitter.event()
					.id(Long.toString(eventId))
					.name(name)
					.data(data, MediaType.APPLICATION_JSON));
		} catch (IOException | IllegalStateException exception) {
			remove(subscription);
		}
	}

	private void remove(Subscription subscription) {
		OrderSubscriptions listeners = subscriptionsByOrder.get(subscription.orderId);
		if (listeners == null) {
			return;
		}
		synchronized (listeners) {
			if (!listeners.listeners.remove(subscription)) {
				return;
			}
			if (listeners.listeners.isEmpty()) {
				subscriptionsByOrder.remove(subscription.orderId, listeners);
				removeRiderOrder(listeners.riderId, subscription.orderId);
			}
		}
	}

	private void changeRider(UUID orderId, OrderSubscriptions listeners, UUID riderId) {
		if (java.util.Objects.equals(listeners.riderId, riderId)) {
			return;
		}
		removeRiderOrder(listeners.riderId, orderId);
		listeners.riderId = riderId;
		if (riderId != null && !listeners.listeners.isEmpty()) {
			ordersByRider.computeIfAbsent(riderId, ignored -> ConcurrentHashMap.newKeySet()).add(orderId);
		}
	}

	private void removeRiderOrder(UUID riderId, UUID orderId) {
		if (riderId == null) {
			return;
		}
		Set<UUID> orders = ordersByRider.get(riderId);
		if (orders != null) {
			orders.remove(orderId);
			if (orders.isEmpty()) {
				ordersByRider.remove(riderId, orders);
			}
		}
	}

	private static final class OrderSubscriptions {
		private final List<Subscription> listeners = new ArrayList<>();
		private UUID riderId;
		private long lastLocationNanos;
	}

	private static final class Subscription {
		private final UUID orderId;
		private final SseEmitter emitter;
		private final AtomicLong sequence = new AtomicLong();
		private Integer lastEtaSeconds;

		private Subscription(UUID orderId, SseEmitter emitter) {
			this.orderId = orderId;
			this.emitter = emitter;
		}
	}

	public record InitialSnapshot(UUID riderId, Integer etaSeconds, TrackingEventPayloads.Snapshot payload) {
	}
}
