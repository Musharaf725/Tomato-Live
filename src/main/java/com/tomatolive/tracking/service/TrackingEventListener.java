package com.tomatolive.tracking.service;

import java.util.UUID;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.tomatolive.tracking.domain.TrackingEvents.OrderStatusChanged;
import com.tomatolive.tracking.domain.TrackingEvents.RiderAssigned;
import com.tomatolive.tracking.domain.TrackingEvents.RiderLocationChanged;
import com.tomatolive.tracking.repo.TrackingRepository;
import com.tomatolive.tracking.repo.TrackingRepository.TrackingOrder;

@Component
public class TrackingEventListener {

	private final TrackingRepository trackingRepository;
	private final TrackingService trackingService;
	private final TrackingSubscriptionRegistry registry;

	public TrackingEventListener(
			TrackingRepository trackingRepository,
			TrackingService trackingService,
			TrackingSubscriptionRegistry registry) {
		this.trackingRepository = trackingRepository;
		this.trackingService = trackingService;
		this.registry = registry;
	}

	@Async("trackingEventExecutor")
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onStatusChanged(OrderStatusChanged event) {
		if (!registry.hasSubscribers(event.orderId())) {
			return;
		}
		TrackingOrder order = findCurrentOrder(event.orderId());
		if (order == null) {
			return;
		}
		registry.updateRider(order.id(), order.riderId());
		registry.publishStatus(
				event.orderId(), event.status(), event.at(), trackingService.etaSeconds(order, event.status()));
	}

	@Async("trackingEventExecutor")
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onRiderAssigned(RiderAssigned event) {
		if (!registry.hasSubscribers(event.orderId())) {
			return;
		}
		TrackingOrder order = findCurrentOrder(event.orderId());
		if (order != null) {
			registry.publishAssignment(
					event.orderId(), order.riderId(), order.riderLat(), order.riderLng(),
					trackingService.etaSeconds(order), event.at());
		}
	}

	@Async("trackingEventExecutor")
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onRiderLocationChanged(RiderLocationChanged event) {
		for (UUID orderId : registry.subscribedOrders(event.riderId())) {
			if (!registry.acquireLocationSlot(orderId)) {
				continue;
			}
			TrackingOrder order = findCurrentOrder(orderId);
			if (order == null || !event.riderId().equals(order.riderId())) {
				continue;
			}
			registry.publishLocation(orderId, event.riderId(), event.lat(), event.lng(),
					trackingService.etaSeconds(order), event.at());
		}
	}

	private TrackingOrder findCurrentOrder(UUID orderId) {
		return trackingRepository.findOrder(orderId).orElse(null);
	}
}
