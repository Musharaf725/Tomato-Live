package com.tomatolive.tracking.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class EtaService {

	private static final double EARTH_RADIUS_KM = 6371.0088;

	private final double averageSpeedKmh;
	private final int prepBufferSeconds;

	public EtaService(
			@Value("${app.tracking.average-speed-kmh:20}") double averageSpeedKmh,
			@Value("${app.tracking.prep-buffer-seconds:60}") int prepBufferSeconds) {
		if (!Double.isFinite(averageSpeedKmh) || averageSpeedKmh <= 0) {
			throw new IllegalArgumentException("AVERAGE_SPEED_KMH must be positive");
		}
		if (prepBufferSeconds < 0) {
			throw new IllegalArgumentException("PREP_BUFFER_SECONDS must not be negative");
		}
		this.averageSpeedKmh = averageSpeedKmh;
		this.prepBufferSeconds = prepBufferSeconds;
	}

	public Integer calculate(String status, Location rider, Location restaurant, Location delivery) {
		if (rider == null || delivery == null) {
			return null;
		}

		double distanceKm;
		int bufferSeconds = 0;
		if ("PICKED_UP".equals(status)) {
			distanceKm = distanceKm(rider, delivery);
		} else if ("ACCEPTED".equals(status) || "READY".equals(status)) {
			if (restaurant == null) {
				return null;
			}
			distanceKm = distanceKm(rider, restaurant) + distanceKm(restaurant, delivery);
			if ("ACCEPTED".equals(status)) {
				bufferSeconds = prepBufferSeconds;
			}
		} else {
			return null;
		}

		long travelSeconds = (long) Math.ceil(distanceKm * 1.3 / averageSpeedKmh * 3600);
		return (int) Math.max(60, travelSeconds + bufferSeconds);
	}

	private double distanceKm(Location first, Location second) {
		double firstLatitude = Math.toRadians(first.lat());
		double secondLatitude = Math.toRadians(second.lat());
		double latitudeDelta = secondLatitude - firstLatitude;
		double longitudeDelta = Math.toRadians(second.lng() - first.lng());
		double haversine = Math.pow(Math.sin(latitudeDelta / 2), 2)
				+ Math.cos(firstLatitude) * Math.cos(secondLatitude)
				* Math.pow(Math.sin(longitudeDelta / 2), 2);
		return 2 * EARTH_RADIUS_KM * Math.asin(Math.sqrt(Math.min(1, haversine)));
	}

	public record Location(double lat, double lng) {
	}
}
