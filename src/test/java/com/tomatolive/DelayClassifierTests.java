package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.tomatolive.support.domain.DelayReason;
import com.tomatolive.support.service.DelayClassifier;

class DelayClassifierTests {

	private final DelayClassifier classifier = new DelayClassifier(5, 20, 2, 60, 1);
	private final Instant now = Instant.parse("2026-12-23T12:00:00Z");

	@Test
	void classifiesNotDelayedOrder() {
		assertReason(DelayReason.NOT_DELAYED, observation("PLACED", "PAID", now.minusSeconds(30)));
	}

	@Test
	void classifiesPaymentPending() {
		assertReason(DelayReason.PAYMENT_PENDING, observation("PLACED", "UNPAID", now.minusSeconds(301)));
	}

	@Test
	void classifiesRestaurantPreparingSlow() {
		DelayClassifier.Observation order = observation("ACCEPTED", "PAID", now.minusSeconds(2000));
		assertReason(DelayReason.RESTAURANT_PREPARING_SLOW, order);
	}

	@Test
	void classifiesNoRiderAvailable() {
		DelayClassifier.Observation order = observation("READY", "PAID", now.minusSeconds(181));
		assertReason(DelayReason.NO_RIDER_AVAILABLE, order);
	}

	@Test
	void classifiesRiderOffersExpired() {
		DelayClassifier.Observation order = observation("READY", "PAID", now.minusSeconds(181));
		order = new DelayClassifier.Observation(
				order.status(), order.paymentStatus(), order.createdAt(), order.statusSince(), order.readyAt(),
				false, false, 2, false, null, null, now);
		assertReason(DelayReason.RIDER_OFFERS_EXPIRED, order);
	}

	@Test
	void classifiesRiderTravelDelayUsingShortConfiguredPromise() {
		DelayClassifier.Observation order = observation("PICKED_UP", "PAID", now.minusSeconds(50));
		order = new DelayClassifier.Observation(
				order.status(), order.paymentStatus(), order.createdAt(), order.statusSince(), order.readyAt(),
				true, true, 0, true, 1L, 20, now);
		DelayClassifier.Classification result = classifier.classify(order);
		assertEquals(DelayReason.RIDER_TRAVEL_DELAY, result.reason());
		assertTrue(result.evidence().contains("Promised time:"));
		assertTrue(result.evidence().contains("current time:"));
		assertTrue(result.evidence().contains("20 seconds"));
	}

	@Test
	void classifiesRiderOffline() {
		DelayClassifier.Observation order = observation("PICKED_UP", "PAID", now.minusSeconds(100));
		order = new DelayClassifier.Observation(
				order.status(), order.paymentStatus(), order.createdAt(), order.statusSince(), order.readyAt(),
				true, true, 0, false, 61L, 20, now);
		assertReason(DelayReason.RIDER_OFFLINE, order);
	}

	@Test
	void classifiesCancelledOrder() {
		assertReason(DelayReason.CANCELLED_ORDER, observation("CANCELLED", "UNPAID", now.minusSeconds(600)));
	}

	@Test
	void classifiesUnknownStatus() {
		assertReason(DelayReason.UNKNOWN, observation("UNKNOWN_STATUS", "PAID", now.minusSeconds(60)));
	}

	private void assertReason(DelayReason expected, DelayClassifier.Observation observation) {
		assertEquals(expected, classifier.classify(observation).reason());
	}

	private DelayClassifier.Observation observation(String status, String payment, Instant createdAt) {
		Instant statusSince = status.equals("ACCEPTED") ? now.minusSeconds(1800) : createdAt;
		Instant readyAt = status.equals("READY") ? now.minusSeconds(180) : createdAt;
		return new DelayClassifier.Observation(
				status, payment, createdAt, statusSince, readyAt,
				false, false, 0, false, null, null, now);
	}
}
