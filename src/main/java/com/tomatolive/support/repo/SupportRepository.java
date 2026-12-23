package com.tomatolive.support.repo;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class SupportRepository {

	private final JdbcTemplate jdbcTemplate;

	public SupportRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public Optional<SupportOrder> findOrder(UUID orderId, UUID actorId, boolean admin) {
		String ownership = admin ? "" : "AND o.customer_id = ?";
		Object[] parameters = admin ? new Object[] { orderId } : new Object[] { orderId, actorId };
		return jdbcTemplate.query("""
				SELECT o.id, o.customer_id, o.restaurant_id, o.rider_id, o.status,
					o.payment_status, o.total, o.created_at, o.updated_at,
					EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - location.updated_at))::bigint AS location_age_seconds,
					COALESCE(location.online, FALSE) AS rider_online,
					location.lat AS rider_lat, location.lng AS rider_lng,
					o.delivery_lat, o.delivery_lng, restaurant.lat AS restaurant_lat,
					restaurant.lng AS restaurant_lng
				FROM orders o
				JOIN restaurants restaurant ON restaurant.id = o.restaurant_id
				LEFT JOIN rider_locations location ON location.rider_id = o.rider_id
				WHERE o.id = ? %s
				""".formatted(ownership), (rs, row) -> new SupportOrder(
				rs.getObject("id", UUID.class),
				rs.getObject("customer_id", UUID.class),
				rs.getObject("restaurant_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getString("payment_status"),
				rs.getBigDecimal("total"),
				rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("updated_at").toInstant(),
				rs.getObject("location_age_seconds", Long.class),
				rs.getBoolean("rider_online"),
				rs.getObject("rider_lat", Double.class),
				rs.getObject("rider_lng", Double.class),
				rs.getDouble("delivery_lat"),
				rs.getDouble("delivery_lng"),
				rs.getDouble("restaurant_lat"),
				rs.getDouble("restaurant_lng")), parameters).stream().findFirst();
	}

	public boolean orderExists(UUID orderId) {
		Boolean exists = jdbcTemplate.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM orders WHERE id = ?)", Boolean.class, orderId);
		return Boolean.TRUE.equals(exists);
	}

	public List<SupportOrder> findActiveOrders() {
		return jdbcTemplate.query("""
				SELECT o.id, o.customer_id, o.restaurant_id, o.rider_id, o.status,
					o.payment_status, o.total, o.created_at, o.updated_at,
					EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP - location.updated_at))::bigint AS location_age_seconds,
					COALESCE(location.online, FALSE) AS rider_online,
					location.lat AS rider_lat, location.lng AS rider_lng,
					o.delivery_lat, o.delivery_lng, restaurant.lat AS restaurant_lat,
					restaurant.lng AS restaurant_lng
				FROM orders o
				JOIN restaurants restaurant ON restaurant.id = o.restaurant_id
				LEFT JOIN rider_locations location ON location.rider_id = o.rider_id
				WHERE o.status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP')
				ORDER BY o.created_at, o.id
				""", (rs, row) -> mapOrder(rs));
	}

	public List<RecentOrder> findRecentOrders(UUID customerId) {
		return jdbcTemplate.query("""
				SELECT id, status
				FROM orders
				WHERE customer_id = ?
				ORDER BY created_at DESC, id DESC
				LIMIT 5
				""", (rs, row) -> new RecentOrder(
				rs.getObject("id", UUID.class), rs.getString("status")), customerId);
	}

	public Optional<UUID> findMostRecentActiveOrderId(UUID customerId) {
		return jdbcTemplate.query("""
				SELECT id
				FROM orders
				WHERE customer_id = ? AND status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP')
				ORDER BY created_at DESC, id DESC
				LIMIT 1
				""", rs -> rs.next() ? Optional.of(rs.getObject("id", UUID.class)) : Optional.empty(),
				customerId);
	}

	public List<StatusHistory> findStatusHistory(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT "from", "to", "at"
				FROM order_status_history
				WHERE order_id = ?
				ORDER BY "at", id
				""", (rs, row) -> new StatusHistory(
				rs.getString("from"), rs.getString("to"), rs.getTimestamp("at").toInstant()), orderId);
	}

	public Instant findLatestStatusAt(UUID orderId, String status) {
		return jdbcTemplate.query("""
				SELECT "at" FROM order_status_history
				WHERE order_id = ? AND "to" = ?
				ORDER BY "at" DESC, id DESC
				LIMIT 1
				""", rs -> rs.next() ? rs.getTimestamp(1).toInstant() : null, orderId, status);
	}

	public List<Offer> findOffers(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT rider_id, status, created_at, expires_at, responded_at
				FROM dispatch_offers
				WHERE order_id = ?
				ORDER BY created_at, id
				""", (rs, row) -> new Offer(
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("expires_at").toInstant(),
				rs.getTimestamp("responded_at") == null ? null : rs.getTimestamp("responded_at").toInstant()),
				orderId);
	}

	public boolean hasAcceptedOffer(UUID orderId) {
		Boolean accepted = jdbcTemplate.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM dispatch_offers
					WHERE order_id = ? AND status = 'ACCEPTED')
				""", Boolean.class, orderId);
		return Boolean.TRUE.equals(accepted);
	}

	private SupportOrder mapOrder(java.sql.ResultSet rs) throws java.sql.SQLException {
		return new SupportOrder(
				rs.getObject("id", UUID.class),
				rs.getObject("customer_id", UUID.class),
				rs.getObject("restaurant_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getString("payment_status"),
				rs.getBigDecimal("total"),
				rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("updated_at").toInstant(),
				rs.getObject("location_age_seconds", Long.class),
				rs.getBoolean("rider_online"),
				rs.getObject("rider_lat", Double.class),
				rs.getObject("rider_lng", Double.class),
				rs.getDouble("delivery_lat"),
				rs.getDouble("delivery_lng"),
				rs.getDouble("restaurant_lat"),
				rs.getDouble("restaurant_lng"));
	}

	public record SupportOrder(
			UUID id,
			UUID customerId,
			UUID restaurantId,
			UUID riderId,
			String status,
			String paymentStatus,
			BigDecimal total,
			Instant createdAt,
			Instant updatedAt,
			Long locationAgeSeconds,
			boolean riderOnline,
			Double riderLat,
			Double riderLng,
			double deliveryLat,
			double deliveryLng,
			double restaurantLat,
			double restaurantLng) {
	}

	public record RecentOrder(UUID id, String status) {
	}

	public record StatusHistory(String from, String to, Instant at) {
	}

	public record Offer(UUID riderId, String status, Instant createdAt, Instant expiresAt, Instant respondedAt) {
	}
}
