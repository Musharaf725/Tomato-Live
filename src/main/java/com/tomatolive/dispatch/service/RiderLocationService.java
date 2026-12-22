package com.tomatolive.dispatch.service;

import java.util.UUID;
import java.time.Instant;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.dispatch.repo.DispatchRepository;
import com.tomatolive.tracking.domain.TrackingEvents.RiderLocationChanged;

@Service
public class RiderLocationService {

	private final DispatchRepository dispatchRepository;
	private final ApplicationEventPublisher eventPublisher;

	public RiderLocationService(
			DispatchRepository dispatchRepository,
			ApplicationEventPublisher eventPublisher) {
		this.dispatchRepository = dispatchRepository;
		this.eventPublisher = eventPublisher;
	}

	@Transactional
	public void update(UUID riderId, double lat, double lng) {
		if (dispatchRepository.upsertLocation(riderId, lat, lng) == 0) {
			throw new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND", "Rider was not found");
		}
		eventPublisher.publishEvent(new RiderLocationChanged(riderId, lat, lng, Instant.now()));
	}
}
