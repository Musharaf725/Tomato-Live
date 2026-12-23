package com.tomatolive.support.api;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.support.domain.DelayReason;

public record SupportAskResponse(
		String answer,
		@JsonProperty("order_id") UUID orderId,
		boolean grounded,
		@JsonProperty("delay_reason") DelayReason delayReason,
		List<Source> sources,
		String mode) {

	public record Source(String tool, @JsonProperty("order_id") UUID orderId) {
	}
}
