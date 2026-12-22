package com.tomatolive.orders.repo;

import java.math.BigDecimal;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {

	private final JdbcTemplate jdbcTemplate;

	public OrderRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public int insertIdempotencyKey(UUID customerId, String key, String requestHash) {
		return jdbcTemplate.update("""
				INSERT INTO idempotency_keys (customer_id, "key", request_hash)
				VALUES (?, ?, ?)
				ON CONFLICT (customer_id, "key") DO NOTHING
				""", customerId, key, requestHash);
	}

	public Optional<IdempotencyRecord> findIdempotencyKey(UUID customerId, String key) {
		return jdbcTemplate.query("""
				SELECT request_hash, order_id
				FROM idempotency_keys
				WHERE customer_id = ? AND "key" = ?
				""", (rs, row) -> new IdempotencyRecord(
				rs.getString("request_hash"), rs.getObject("order_id", UUID.class)), customerId, key)
				.stream().findFirst();
	}

	public void insertOrder(
			UUID id,
			UUID customerId,
			UUID restaurantId,
			BigDecimal total,
			double deliveryLat,
			double deliveryLng) {
		jdbcTemplate.update("""
				INSERT INTO orders (
					id, customer_id, restaurant_id, status, payment_status, total,
					delivery_lat, delivery_lng
				) VALUES (?, ?, ?, 'PLACED', 'UNPAID', ?, ?, ?)
				""", id, customerId, restaurantId, total, deliveryLat, deliveryLng);
	}

	public void insertItems(UUID orderId, List<ItemRecord> items) {
		for (int index = 0; index < items.size(); index++) {
			ItemRecord item = items.get(index);
			jdbcTemplate.update("""
					INSERT INTO order_items (order_id, line_number, name, quantity, unit_price)
					VALUES (?, ?, ?, ?, ?)
					""", orderId, index + 1, item.name(), item.quantity(), item.unitPrice());
		}
	}

	public void attachOrderToIdempotencyKey(UUID customerId, String key, UUID orderId) {
		jdbcTemplate.update("""
				UPDATE idempotency_keys
				SET order_id = ?
				WHERE customer_id = ? AND "key" = ?
				""", orderId, customerId, key);
	}

	public Optional<OrderRecord> findOrder(UUID id) {
		return jdbcTemplate.query("""
				SELECT id, customer_id, restaurant_id, rider_id, status, payment_status, total
				FROM orders WHERE id = ?
				""", (rs, row) -> new OrderRecord(
				rs.getObject("id", UUID.class),
				rs.getObject("customer_id", UUID.class),
				rs.getObject("restaurant_id", UUID.class),
				rs.getObject("rider_id", UUID.class),
				rs.getString("status"),
				rs.getString("payment_status"),
				rs.getBigDecimal("total")), id).stream().findFirst();
	}

	public List<ItemRecord> findItems(UUID orderId) {
		return jdbcTemplate.query("""
				SELECT name, quantity, unit_price
				FROM order_items
				WHERE order_id = ?
				ORDER BY line_number
				""", (rs, row) -> new ItemRecord(
				rs.getString("name"), rs.getInt("quantity"), rs.getBigDecimal("unit_price")), orderId);
	}

	public int updateStatus(UUID orderId, String expectedStatus, String newStatus, boolean requirePaid) {
		String paymentCondition = requirePaid ? " AND payment_status = 'PAID'" : "";
		return jdbcTemplate.update("""
				UPDATE orders
				SET status = ?, updated_at = CURRENT_TIMESTAMP
				WHERE id = ? AND status = ?
				""" + paymentCondition, newStatus, orderId, expectedStatus);
	}

	public void insertHistory(UUID orderId, String from, String to, UUID actorId) {
		jdbcTemplate.update("""
				INSERT INTO order_status_history (order_id, "from", "to", actor_id)
				VALUES (?, ?, ?, ?)
				""", new Object[] { orderId, from, to, actorId },
				new int[] { Types.OTHER, Types.VARCHAR, Types.VARCHAR, Types.OTHER });
	}

	public void insertOutboxEvent(UUID orderId, String type) {
		String payload = "{\"order_id\":\"" + orderId + "\",\"status\":\"" + type.substring("ORDER_".length()) + "\"}";
		jdbcTemplate.update("""
				INSERT INTO outbox_events (type, aggregate_id, payload)
				VALUES (?, ?, ?::jsonb)
				""", type, orderId, payload);
	}

	public boolean paymentEventExists(String eventId) {
		Boolean exists = jdbcTemplate.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM payment_events WHERE event_id = ?)",
				Boolean.class, eventId);
		return Boolean.TRUE.equals(exists);
	}

	public int insertPaymentEvent(String eventId, UUID orderId, BigDecimal amount) {
		return jdbcTemplate.update("""
				INSERT INTO payment_events (event_id, order_id, amount)
				VALUES (?, ?, ?)
				ON CONFLICT (event_id) DO NOTHING
				""", eventId, orderId, amount);
	}

	public int markPaidAndAcceptPlacedOrder(UUID orderId) {
		return jdbcTemplate.update("""
				UPDATE orders
				SET payment_status = 'PAID',
					status = CASE WHEN status = 'PLACED' THEN 'ACCEPTED' ELSE status END,
					updated_at = CURRENT_TIMESTAMP
				WHERE id = ? AND status <> 'CANCELLED'
				""", orderId);
	}

	public Optional<String> findUserRole(UUID userId) {
		return jdbcTemplate.query(
				"SELECT role FROM users WHERE id = ?",
				(rs, row) -> rs.getString("role"), userId).stream().findFirst();
	}

	public record IdempotencyRecord(String requestHash, UUID orderId) {
	}

	public record OrderRecord(
			UUID id,
			UUID customerId,
			UUID restaurantId,
			UUID riderId,
			String status,
			String paymentStatus,
			BigDecimal total) {
	}

	public record ItemRecord(String name, int quantity, BigDecimal unitPrice) {
	}
}
