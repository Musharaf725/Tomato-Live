package com.tomatolive.tracking.repo;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class TrackingRepository {

	private final JdbcTemplate jdbcTemplate;

	public TrackingRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public Optional<TrackingOrder> findOrder(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT o.id, o.customer_id, o.restaurant_id, o.rider_id, o.status,
					o.delivery_lat, o.delivery_lng, restaurant.lat AS restaurant_lat,
					restaurant.lng AS restaurant_lng, location.lat AS rider_lat,
					location.lng AS rider_lng
				FROM orders o
				JOIN restaurants restaurant ON restaurant.id = o.restaurant_id
				LEFT JOIN rider_locations location ON location.rider_id = o.rider_id
				WHERE o.id = ?
				""", (rs, row) -> new TrackingOrder(
				rs.getObject("id", UUID.class),
				rs.getObject("customer_id", UUID.class),
				rs.getObject("restaurant_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getObject("delivery_lat", Double.class),
				rs.getObject("delivery_lng", Double.class),
				rs.getObject("restaurant_lat", Double.class),
				rs.getObject("restaurant_lng", Double.class),
				rs.getObject("rider_lat", Double.class),
				rs.getObject("rider_lng", Double.class)), orderId).stream().findFirst();
	}

	public record TrackingOrder(
			UUID id,
			UUID customerId,
			UUID restaurantId,
			UUID riderId,
			String status,
			Double deliveryLat,
			Double deliveryLng,
			Double restaurantLat,
			Double restaurantLng,
			Double riderLat,
			Double riderLng) {

		public EtaLocation delivery() {
			return location(deliveryLat, deliveryLng);
		}

		public EtaLocation restaurant() {
			return location(restaurantLat, restaurantLng);
		}

		public EtaLocation rider() {
			return location(riderLat, riderLng);
		}

		private EtaLocation location(Double lat, Double lng) {
			return lat == null || lng == null ? null : new EtaLocation(lat, lng);
		}
	}

	public record EtaLocation(double lat, double lng) {
	}
}
