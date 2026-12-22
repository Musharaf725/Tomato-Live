package com.tomatolive.dispatch.repo;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OutboxRepository {

	private final JdbcTemplate jdbcTemplate;

	public OutboxRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public Optional<OutboxEvent> lockNextAvailable() {
		return jdbcTemplate.query("""
				SELECT id, type, aggregate_id
				FROM outbox_events
				WHERE processed_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP
				ORDER BY id
				LIMIT 1
				FOR UPDATE SKIP LOCKED
				""", (rs, row) -> new OutboxEvent(
				rs.getLong("id"), rs.getString("type"), rs.getObject("aggregate_id", UUID.class)))
				.stream().findFirst();
	}

	public int markProcessed(long id) {
		return jdbcTemplate.update("""
				UPDATE outbox_events
				SET processed_at = CURRENT_TIMESTAMP
				WHERE id = ? AND processed_at IS NULL
				""", id);
	}

	public int scheduleRetry(long id) {
		return jdbcTemplate.update("""
				UPDATE outbox_events
				SET attempts = attempts + 1,
					next_attempt_at = CURRENT_TIMESTAMP
						+ make_interval(secs => LEAST(300, power(2, LEAST(attempts, 8))::integer))
				WHERE id = ? AND processed_at IS NULL
				""", id);
	}

	public record OutboxEvent(long id, String type, UUID aggregateId) {
	}
}
