package com.tomatolive.support.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.support.domain.DelayReason;

public record AdminDelayReport(List<DelayedOrder> orders, Map<DelayReason, Long> summary) {

	public record DelayedOrder(
			@JsonProperty("order_id") UUID orderId,
			String status,
			@JsonProperty("delay_reason") DelayReason delayReason,
			String evidence,
			long ageSeconds) {
	}
}
