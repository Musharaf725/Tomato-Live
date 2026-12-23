package com.tomatolive.dispatch.service;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.dispatch.repo.DispatchRepository;
import com.tomatolive.dispatch.repo.DispatchRepository.OptionalDispatchOrder;

@Service
public class DispatchService {

	private final DispatchRepository dispatchRepository;
	private final double radiusKm;
	private final int offerTtlSeconds;
	private final int locationOfflineSeconds;
	private final int reofferCooldownSeconds;

	public DispatchService(
			DispatchRepository dispatchRepository,
			@Value("${app.dispatch.radius-km:5}") double radiusKm,
			@Value("${app.dispatch.offer-ttl-seconds:30}") int offerTtlSeconds,
			@Value("${app.dispatch.location-offline-seconds:60}") int locationOfflineSeconds,
			@Value("${app.dispatch.reoffer-cooldown-seconds:120}") int reofferCooldownSeconds) {
		this.dispatchRepository = dispatchRepository;
		this.radiusKm = radiusKm;
		this.offerTtlSeconds = offerTtlSeconds;
		this.locationOfflineSeconds = locationOfflineSeconds;
		this.reofferCooldownSeconds = reofferCooldownSeconds;
	}

	@Transactional
	public boolean dispatch(UUID orderId) {
		OptionalDispatchOrder order = dispatchRepository.lockOrderForDispatch(orderId);
		if (order == null
				|| !"READY".equals(order.status())
				|| order.riderId() != null
				|| order.restaurantLat() == null
				|| order.restaurantLng() == null
				|| dispatchRepository.hasLiveOffer(orderId)) {
			return false;
		}

		List<UUID> candidates = dispatchRepository.findNearbyUntriedRiders(
				order.id(), order.restaurantLat(), order.restaurantLng(), radiusKm,
				locationOfflineSeconds, reofferCooldownSeconds);
		for (UUID riderId : candidates) {
			if (dispatchRepository.reserveCapacity(riderId) == 0) {
				continue;
			}
			dispatchRepository.insertOffer(UUID.randomUUID(), order.id(), riderId, offerTtlSeconds);
			return true;
		}
		return false;
	}
}
