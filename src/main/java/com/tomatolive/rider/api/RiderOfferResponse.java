package com.tomatolive.rider.api;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RiderOfferResponse(List<Offer> offers) {

	public record Offer(
			@JsonProperty("offer_id") UUID offerId,
			@JsonProperty("order_id") UUID orderId) {
	}
}
