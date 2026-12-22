package com.tomatolive.orders.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CreateOrderRequest(
		@NotNull @JsonProperty("restaurant_id") @JsonAlias("restaurantId") UUID restaurantId,
		@NotEmpty @Size(max = 100) List<@Valid OrderItemRequest> items,
		@NotNull @DecimalMin("-90.0") @DecimalMax("90.0")
		@JsonProperty("delivery_lat") @JsonAlias("deliveryLat") Double deliveryLat,
		@NotNull @DecimalMin("-180.0") @DecimalMax("180.0")
		@JsonProperty("delivery_lng") @JsonAlias("deliveryLng") Double deliveryLng) {

	public record OrderItemRequest(
			@NotBlank @Size(max = 200) String name,
			@NotNull @Positive @JsonAlias("qty") Integer quantity,
			@NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2)
			@JsonProperty("unit_price") @JsonAlias("price") BigDecimal unitPrice) {
	}
}
