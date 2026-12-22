package com.tomatolive.dispatch.service;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.dispatch.repo.DispatchRepository;

@Service
public class RiderLocationService {

	private final DispatchRepository dispatchRepository;

	public RiderLocationService(DispatchRepository dispatchRepository) {
		this.dispatchRepository = dispatchRepository;
	}

	public void update(UUID riderId, double lat, double lng) {
		if (dispatchRepository.upsertLocation(riderId, lat, lng) == 0) {
			throw new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND", "Rider was not found");
		}
	}
}
