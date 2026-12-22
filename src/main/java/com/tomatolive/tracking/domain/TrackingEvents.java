package com.tomatolive.tracking.domain;

import java.time.Instant;
import java.util.UUID;

public final class TrackingEvents {

	private TrackingEvents() {
	}

	public record OrderStatusChanged(UUID orderId, String status, Instant at) {
	}

	public record RiderAssigned(UUID orderId, UUID riderId, Instant at) {
	}

	public record RiderLocationChanged(UUID riderId, double lat, double lng, Instant at) {
	}
}
