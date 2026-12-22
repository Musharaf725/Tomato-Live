package com.tomatolive.tracking.service;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.tracking.api.TrackingEventPayloads;
import com.tomatolive.tracking.repo.TrackingRepository;
import com.tomatolive.tracking.repo.TrackingRepository.TrackingOrder;
import com.tomatolive.tracking.service.EtaService.Location;

@Service
public class TrackingService {

	private final TrackingRepository trackingRepository;
	private final EtaService etaService;
	private final TrackingSubscriptionRegistry registry;

	public TrackingService(
			TrackingRepository trackingRepository,
			EtaService etaService,
			TrackingSubscriptionRegistry registry) {
		this.trackingRepository = trackingRepository;
		this.etaService = etaService;
		this.registry = registry;
	}

	public SseEmitter subscribe(UUID orderId, UUID actorId, boolean admin) {
		return registry.subscribe(orderId, () -> {
			TrackingOrder order = findOrder(orderId);
			authorize(order, actorId, admin);
			Integer eta = etaSeconds(order);
			TrackingEventPayloads.Rider rider = order.riderId() == null ? null
					: new TrackingEventPayloads.Rider(order.riderId(), order.riderLat(), order.riderLng());
			TrackingEventPayloads.Snapshot snapshot = new TrackingEventPayloads.Snapshot(
					order.id(), order.status(), rider, eta);
			return new TrackingSubscriptionRegistry.InitialSnapshot(order.riderId(), eta, snapshot);
		});
	}

	public Integer etaSeconds(TrackingOrder order) {
		return etaSeconds(order, order.status());
	}

	public Integer etaSeconds(TrackingOrder order, String status) {
		return etaService.calculate(
				status,
				toLocation(order.rider()),
				toLocation(order.restaurant()),
				toLocation(order.delivery()));
	}

	public TrackingOrder findOrder(UUID orderId) {
		return trackingRepository.findOrder(orderId).orElseThrow(() ->
				new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order " + orderId + " was not found"));
	}

	public void authorize(TrackingOrder order, UUID actorId, boolean admin) {
		if (!admin
				&& !actorId.equals(order.customerId())
				&& !actorId.equals(order.restaurantId())
				&& !actorId.equals(order.riderId())) {
			throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Access is denied");
		}
	}

	private Location toLocation(TrackingRepository.EtaLocation location) {
		return location == null ? null : new Location(location.lat(), location.lng());
	}
}
