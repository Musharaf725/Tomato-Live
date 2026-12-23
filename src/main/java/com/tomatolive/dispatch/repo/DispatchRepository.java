package com.tomatolive.dispatch.repo;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DispatchRepository {

	private static final String HAVERSINE_KM = """
			6371.0088 * 2 * asin(sqrt(least(1.0,
				power(sin(radians(location.lat - ?) / 2), 2)
				+ cos(radians(?)) * cos(radians(location.lat))
				* power(sin(radians(location.lng - ?) / 2), 2)
			)))
			""";

	private final JdbcTemplate jdbcTemplate;

	public DispatchRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public int upsertLocation(UUID riderId, double lat, double lng) {
		return jdbcTemplate.update("""
				INSERT INTO rider_locations (rider_id, lat, lng, updated_at, online)
				SELECT id, ?, ?, CURRENT_TIMESTAMP, TRUE FROM riders WHERE id = ?
				ON CONFLICT (rider_id) DO UPDATE
				SET lat = EXCLUDED.lat, lng = EXCLUDED.lng,
					updated_at = CURRENT_TIMESTAMP, online = TRUE
				""", lat, lng, riderId);
	}

	public List<UUID> markOfflineLocations(int offlineSeconds) {
		return jdbcTemplate.query("""
				UPDATE rider_locations
				SET online = FALSE
				WHERE online = TRUE
					AND updated_at <= CURRENT_TIMESTAMP - (? * INTERVAL '1 second')
				RETURNING rider_id
				""", (rs, row) -> rs.getObject("rider_id", UUID.class), offlineSeconds);
	}

	public OptionalDispatchOrder lockOrderForDispatch(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT o.id, o.status, o.rider_id, o.restaurant_id, r.lat AS restaurant_lat, r.lng AS restaurant_lng
				FROM orders o
				LEFT JOIN restaurants r ON r.id = o.restaurant_id
				WHERE o.id = ?
				FOR UPDATE OF o
				""", (rs, row) -> new OptionalDispatchOrder(
				rs.getObject("id", UUID.class),
				rs.getString("status"),
				rs.getObject("rider_id", UUID.class),
				rs.getObject("restaurant_id", UUID.class),
				rs.getObject("restaurant_lat", Double.class),
				rs.getObject("restaurant_lng", Double.class)), orderId)
				.stream().findFirst().orElse(null);
	}

	public boolean hasLiveOffer(UUID orderId) {
		Boolean exists = jdbcTemplate.queryForObject("""
				SELECT EXISTS (
					SELECT 1 FROM dispatch_offers
					WHERE order_id = ? AND status IN ('PENDING', 'ACCEPTED')
				)
				""", Boolean.class, orderId);
		return Boolean.TRUE.equals(exists);
	}

	public LockedOrder lockOrderForOffer(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT id, status, rider_id
				FROM orders
				WHERE id = ?
				FOR UPDATE
				""", (rs, row) -> new LockedOrder(
				rs.getObject("id", UUID.class),
				rs.getString("status"),
				rs.getObject("rider_id", UUID.class)), orderId)
				.stream().findFirst().orElse(null);
	}

	public List<UUID> findNearbyUntriedRiders(
			UUID orderId,
			double restaurantLat,
			double restaurantLng,
			double radiusKm,
			int offlineSeconds,
			int reofferCooldownSeconds) {
		double latDelta = radiusKm / 111.32;
		double minLat = Math.max(-90.0, restaurantLat - latDelta);
		double maxLat = Math.min(90.0, restaurantLat + latDelta);
		double cosLatitude = Math.cos(Math.toRadians(restaurantLat));
		boolean allLongitudes = Math.abs(cosLatitude) < 0.000001;
		double lngDelta = allLongitudes ? 180.0 : Math.min(180.0, radiusKm / (111.32 * Math.abs(cosLatitude)));
		double minLng = restaurantLng - lngDelta;
		double maxLng = restaurantLng + lngDelta;
		String longitudeCondition;
		List<Object> longitudeArguments = new ArrayList<>();
		if (allLongitudes) {
			longitudeCondition = "";
		} else if (minLng < -180.0) {
			longitudeCondition = " AND (location.lng >= ? OR location.lng <= ?)";
			longitudeArguments.add(minLng + 360.0);
			longitudeArguments.add(maxLng);
		} else if (maxLng > 180.0) {
			longitudeCondition = " AND (location.lng >= ? OR location.lng <= ?)";
			longitudeArguments.add(minLng);
			longitudeArguments.add(maxLng - 360.0);
		} else {
			longitudeCondition = " AND location.lng BETWEEN ? AND ?";
			longitudeArguments.add(minLng);
			longitudeArguments.add(maxLng);
		}

		String sql = """
				WITH candidates AS (
					SELECT location.rider_id, %s AS distance_km
					FROM rider_locations location
					JOIN riders rider ON rider.id = location.rider_id
					WHERE location.online = TRUE
						AND location.updated_at > CURRENT_TIMESTAMP - (? * INTERVAL '1 second')
						AND location.lat BETWEEN ? AND ?
						AND rider.active_count < rider.capacity
						%s
						AND NOT EXISTS (
							SELECT 1 FROM dispatch_offers previous
							WHERE previous.order_id = ? AND previous.rider_id = location.rider_id
								AND (previous.status = 'REJECTED'
									OR previous.created_at > clock_timestamp()
										- (? * INTERVAL '1 second'))
						)
				)
				SELECT rider_id
				FROM candidates
				WHERE distance_km <= ?
				ORDER BY distance_km, rider_id
				LIMIT 10
				""".formatted(HAVERSINE_KM, longitudeCondition);
		List<Object> arguments = new ArrayList<>(List.of(
				restaurantLat, restaurantLat, restaurantLng,
				offlineSeconds, minLat, maxLat));
		arguments.addAll(longitudeArguments);
		arguments.add(orderId);
		arguments.add(reofferCooldownSeconds);
		arguments.add(radiusKm);
		return jdbcTemplate.query(sql,
				(rs, row) -> rs.getObject("rider_id", UUID.class), arguments.toArray());
	}

	public int reserveCapacity(UUID riderId) {
		return jdbcTemplate.update("""
				UPDATE riders
				SET active_count = active_count + 1
				WHERE id = ? AND active_count < capacity
				""", riderId);
	}

	public void releaseCapacity(UUID riderId, int count) {
		if (count <= 0) {
			return;
		}
		jdbcTemplate.update("""
				UPDATE riders
				SET active_count = GREATEST(active_count - ?, 0)
				WHERE id = ?
				""", count, riderId);
	}

	public void insertOffer(UUID offerId, UUID orderId, UUID riderId, int ttlSeconds) {
		jdbcTemplate.update("""
				INSERT INTO dispatch_offers (id, order_id, rider_id, status, expires_at)
				VALUES (?, ?, ?, 'PENDING', CURRENT_TIMESTAMP + (? * INTERVAL '1 second'))
				""", offerId, orderId, riderId, ttlSeconds);
	}

	public List<OfferSummary> findRiderPendingOffers(UUID riderId) {
		return jdbcTemplate.query("""
				SELECT id, order_id
				FROM dispatch_offers
				WHERE rider_id = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
				ORDER BY created_at, id
				""", (rs, row) -> new OfferSummary(
				rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class)), riderId);
	}

	public OfferRecord findOffer(UUID offerId, UUID riderId) {
		return jdbcTemplate.query("""
				SELECT id, order_id, rider_id, status, expires_at <= clock_timestamp() AS past_due
				FROM dispatch_offers
				WHERE id = ? AND rider_id = ?
				""", (rs, row) -> new OfferRecord(
				rs.getObject("id", UUID.class),
				rs.getObject("order_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getBoolean("past_due")), offerId, riderId)
				.stream().findFirst().orElse(null);
	}

	public int acceptOffer(UUID offerId, UUID riderId) {
		return jdbcTemplate.update("""
				UPDATE dispatch_offers
				SET status = 'ACCEPTED', responded_at = CURRENT_TIMESTAMP
				WHERE id = ? AND rider_id = ? AND status = 'PENDING'
					AND expires_at > clock_timestamp()
				""", offerId, riderId);
	}

	public int rejectOffer(UUID offerId, UUID riderId) {
		return jdbcTemplate.update("""
				UPDATE dispatch_offers
				SET status = 'REJECTED', responded_at = CURRENT_TIMESTAMP
				WHERE id = ? AND rider_id = ? AND status = 'PENDING'
					AND expires_at > clock_timestamp()
				""", offerId, riderId);
	}

	public int assignOrderRider(UUID orderId, UUID riderId) {
		return jdbcTemplate.update("""
				UPDATE orders
				SET rider_id = ?, updated_at = CURRENT_TIMESTAMP
				WHERE id = ? AND status = 'READY' AND rider_id IS NULL
				""", riderId, orderId);
	}

	public List<UUID> findExpiredOrderIds(int limit) {
		return jdbcTemplate.query("""
				SELECT DISTINCT order_id
				FROM dispatch_offers
				WHERE status = 'PENDING' AND expires_at <= clock_timestamp()
				ORDER BY order_id
				LIMIT ?
				""", (rs, row) -> rs.getObject("order_id", UUID.class), limit);
	}

	public List<OfferRecord> findExpiredPendingOffersForOrder(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT id, order_id, rider_id, status, TRUE AS past_due
				FROM dispatch_offers
				WHERE order_id = ? AND status = 'PENDING' AND expires_at <= clock_timestamp()
				ORDER BY id
				FOR UPDATE
				""", (rs, row) -> new OfferRecord(
				rs.getObject("id", UUID.class),
				rs.getObject("order_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getBoolean("past_due")), orderId);
	}

	public int expirePendingOffer(UUID offerId) {
		return jdbcTemplate.update("""
				UPDATE dispatch_offers
				SET status = 'EXPIRED', responded_at = CURRENT_TIMESTAMP
				WHERE id = ? AND status = 'PENDING' AND expires_at <= clock_timestamp()
				""", offerId);
	}

	public List<OfferRecord> findPendingOffersForRider(UUID riderId) {
		return jdbcTemplate.query("""
				SELECT id, order_id, rider_id, status, expires_at <= clock_timestamp() AS past_due
				FROM dispatch_offers
				WHERE rider_id = ? AND status = 'PENDING'
				ORDER BY order_id, id
				""", (rs, row) -> new OfferRecord(
				rs.getObject("id", UUID.class),
				rs.getObject("order_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getBoolean("past_due")), riderId);
	}

	public OfferRecord findPendingOfferForOrderAndRider(UUID orderId, UUID riderId) {
		return jdbcTemplate.query("""
				SELECT id, order_id, rider_id, status, expires_at <= clock_timestamp() AS past_due
				FROM dispatch_offers
				WHERE order_id = ? AND rider_id = ? AND status = 'PENDING'
				FOR UPDATE
				""", (rs, row) -> new OfferRecord(
				rs.getObject("id", UUID.class),
				rs.getObject("order_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getBoolean("past_due")), orderId, riderId)
				.stream().findFirst().orElse(null);
	}

	public List<OfferRecord> findLiveOffersForOrder(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT id, order_id, rider_id, status, expires_at <= clock_timestamp() AS past_due
				FROM dispatch_offers
				WHERE order_id = ? AND status IN ('PENDING', 'ACCEPTED')
				ORDER BY rider_id, id
				FOR UPDATE
				""", (rs, row) -> new OfferRecord(
				rs.getObject("id", UUID.class),
				rs.getObject("order_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getBoolean("past_due")), orderId);
	}

	public int cancelOffer(UUID offerId) {
		return jdbcTemplate.update("""
				UPDATE dispatch_offers
				SET status = 'CANCELLED', responded_at = CURRENT_TIMESTAMP
				WHERE id = ? AND status IN ('PENDING', 'ACCEPTED')
				""", offerId);
	}

	public List<UUID> findStuckReadyOrders(int limit) {
		return jdbcTemplate.query("""
				SELECT order_row.id
				FROM orders order_row
				WHERE order_row.status = 'READY' AND order_row.rider_id IS NULL
					AND NOT EXISTS (
						SELECT 1 FROM dispatch_offers offer
						WHERE offer.order_id = order_row.id
							AND offer.status IN ('PENDING', 'ACCEPTED')
					)
				ORDER BY order_row.updated_at, order_row.id
				LIMIT ?
				""", (rs, row) -> rs.getObject("id", UUID.class), limit);
	}

	public void enqueueReadyOrder(UUID orderId) {
		jdbcTemplate.update("""
				INSERT INTO outbox_events (type, aggregate_id, payload)
				VALUES ('ORDER_READY', ?, ?::jsonb)
				""", orderId, "{\"order_id\":\"" + orderId + "\",\"status\":\"READY\"}");
	}

	public record OptionalDispatchOrder(
			UUID id,
			String status,
			UUID riderId,
			UUID restaurantId,
			Double restaurantLat,
			Double restaurantLng) {
	}

	public record LockedOrder(UUID id, String status, UUID riderId) {
	}

	public record OfferSummary(UUID offerId, UUID orderId) {
	}

	public record OfferRecord(UUID id, UUID orderId, UUID riderId, String status, boolean pastDue) {
	}
}
