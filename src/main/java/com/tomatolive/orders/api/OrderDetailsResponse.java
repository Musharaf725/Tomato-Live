package com.tomatolive.orders.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

public record OrderDetailsResponse(
		UUID id,
		String status,
		BigDecimal total,
		@JsonProperty("payment_status") String paymentStatus,
		@JsonProperty("restaurant_id") UUID restaurantId,
		@JsonProperty("customer_id") UUID customerId,
		@JsonProperty("rider_id") UUID riderId,
		@JsonProperty("eta_seconds") Integer etaSeconds,
		List<Item> items) {

	public record Item(String name, int quantity, @JsonProperty("unit_price") BigDecimal unitPrice) {
	}
}
