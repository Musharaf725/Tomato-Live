package com.tomatolive.support.api;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import com.fasterxml.jackson.annotation.JsonProperty;

public record SupportAskRequest(
		@NotBlank @Size(min = 1, max = 500) String question,
		@JsonProperty("order_id") UUID orderId) {
}
