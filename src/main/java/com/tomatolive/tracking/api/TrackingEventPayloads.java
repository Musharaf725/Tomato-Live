package com.tomatolive.tracking.api;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

public final class TrackingEventPayloads {

	private TrackingEventPayloads() {
	}

	public record Snapshot(
			@JsonProperty("order_id") UUID orderId,
			String status,
			Rider rider,
			@JsonProperty("eta_seconds") Integer etaSeconds) {
	}

	public record Rider(UUID id, Double lat, Double lng) {
	}

	public record Status(
			@JsonProperty("order_id") UUID orderId,
			String status,
			Instant at) {
	}

	public record Location(
			@JsonProperty("order_id") UUID orderId,
			@JsonProperty("rider_id") UUID riderId,
			double lat,
			double lng,
			@JsonProperty("eta_seconds") Integer etaSeconds,
			Instant at) {
	}

	public record Eta(
			@JsonProperty("order_id") UUID orderId,
			@JsonProperty("eta_seconds") Integer etaSeconds,
			Instant at) {
	}
}
