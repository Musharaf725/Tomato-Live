package com.tomatolive.support.service;

import java.time.Duration;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.tomatolive.support.domain.DelayReason;

@Service
public class DelayClassifier {

	private final Duration paymentPendingThreshold;
	private final Duration preparingThreshold;
	private final Duration noRiderThreshold;
	private final Duration riderOfflineThreshold;
	private final int promisedDeliveryMinutes;

	public DelayClassifier(
			@Value("${app.support.payment-pending-minutes:5}") long paymentPendingMinutes,
			@Value("${app.support.preparing-minutes:20}") long preparingMinutes,
			@Value("${app.support.no-rider-minutes:2}") long noRiderMinutes,
			@Value("${app.support.rider-offline-seconds:60}") long riderOfflineSeconds,
			@Value("${app.support.promised-delivery-minutes:45}") int promisedDeliveryMinutes) {
		if (paymentPendingMinutes < 0 || preparingMinutes < 0 || noRiderMinutes < 0
				|| riderOfflineSeconds < 0 || promisedDeliveryMinutes <= 0) {
			throw new IllegalArgumentException("Support delay thresholds must be non-negative");
		}
		this.paymentPendingThreshold = Duration.ofMinutes(paymentPendingMinutes);
		this.preparingThreshold = Duration.ofMinutes(preparingMinutes);
		this.noRiderThreshold = Duration.ofMinutes(noRiderMinutes);
		this.riderOfflineThreshold = Duration.ofSeconds(riderOfflineSeconds);
		this.promisedDeliveryMinutes = promisedDeliveryMinutes;
	}

	public Classification classify(Observation observation) {
		Instant now = observation.now();
		Instant createdAt = observation.createdAt();
		long ageSeconds = Math.max(0, Duration.between(createdAt, now).getSeconds());

		if ("CANCELLED".equals(observation.status())) {
			return result(DelayReason.CANCELLED_ORDER, "The order is cancelled.", ageSeconds);
		}
		if ("PLACED".equals(observation.status())) {
			if ("UNPAID".equals(observation.paymentStatus())
					&& olderThan(createdAt, now, paymentPendingThreshold)) {
				return result(DelayReason.PAYMENT_PENDING,
						"Payment has been pending for " + ageSeconds + " seconds.", ageSeconds);
			}
			return result(DelayReason.NOT_DELAYED, "No configured delay threshold has been exceeded.", ageSeconds);
		}
		if ("ACCEPTED".equals(observation.status())) {
			Instant acceptedAt = observation.statusSince() == null ? createdAt : observation.statusSince();
			long elapsed = Math.max(0, Duration.between(acceptedAt, now).getSeconds());
			if (olderThan(acceptedAt, now, preparingThreshold)) {
				return result(DelayReason.RESTAURANT_PREPARING_SLOW,
						"The order has been ACCEPTED for " + elapsed + " seconds.", ageSeconds);
			}
			return result(DelayReason.NOT_DELAYED, "The ACCEPTED duration is within the configured threshold.", ageSeconds);
		}
		if ("READY".equals(observation.status())) {
			Instant readyAt = observation.readyAt() == null ? createdAt : observation.readyAt();
			long elapsed = Math.max(0, Duration.between(readyAt, now).getSeconds());
			if (!observation.acceptedRider() && olderThan(readyAt, now, noRiderThreshold)) {
				DelayReason reason = observation.expiredOffers() >= 2
						? DelayReason.RIDER_OFFERS_EXPIRED : DelayReason.NO_RIDER_AVAILABLE;
				return result(reason,
						"The order has been READY for " + elapsed + " seconds with "
								+ observation.expiredOffers() + " expired offers and no accepted rider.",
						ageSeconds);
			}
			return result(DelayReason.NOT_DELAYED, "A rider is assigned or the READY duration is within threshold.", ageSeconds);
		}
		if ("PICKED_UP".equals(observation.status())) {
			if (observation.riderAssigned()
					&& (observation.locationAgeSeconds() == null
							|| observation.locationAgeSeconds() > riderOfflineThreshold.getSeconds()
							|| !observation.riderOnline())) {
				return result(DelayReason.RIDER_OFFLINE,
						"Rider location age is " + ageText(observation.locationAgeSeconds())
								+ "; online=" + observation.riderOnline() + ".",
						ageSeconds);
			}
			Instant promisedAt = createdAt.plusSeconds(Duration.ofMinutes(promisedDeliveryMinutes).getSeconds());
			Instant etaArrival = observation.etaSeconds() == null ? null : now.plusSeconds(observation.etaSeconds());
			if (now.isAfter(promisedAt) || etaArrival != null && etaArrival.isAfter(promisedAt)) {
				return result(DelayReason.RIDER_TRAVEL_DELAY,
						"Promised time: " + promisedAt + "; current time: " + now
								+ "; ETA: " + (observation.etaSeconds() == null
										? "unavailable" : observation.etaSeconds() + " seconds."),
						ageSeconds);
			}
			return result(DelayReason.NOT_DELAYED, "The delivery is within the promised time.", ageSeconds);
		}
		if ("DELIVERED".equals(observation.status())) {
			return result(DelayReason.NOT_DELAYED, "The order is delivered.", ageSeconds);
		}
		return result(DelayReason.UNKNOWN, "The order status is not recognized by delay classification.", ageSeconds);
	}

	private boolean olderThan(Instant since, Instant now, Duration threshold) {
		return Duration.between(since, now).compareTo(threshold) > 0;
	}

	private String ageText(Long seconds) {
		return seconds == null ? "unavailable" : seconds + " seconds";
	}

	private Classification result(DelayReason reason, String evidence, long ageSeconds) {
		return new Classification(reason, evidence, ageSeconds);
	}

	public record Observation(
			String status,
			String paymentStatus,
			Instant createdAt,
			Instant statusSince,
			Instant readyAt,
			boolean riderAssigned,
			boolean acceptedRider,
			int expiredOffers,
			boolean riderOnline,
			Long locationAgeSeconds,
			Integer etaSeconds,
			Instant now) {
	}

	public record Classification(DelayReason reason, String evidence, long ageSeconds) {
	}
}
