package com.tomatolive.rider.api;

import com.fasterxml.jackson.annotation.JsonAlias;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

public record RiderLocationRequest(
		@NotNull @DecimalMin("-90.0") @DecimalMax("90.0") @JsonAlias("latitude") Double lat,
		@NotNull @DecimalMin("-180.0") @DecimalMax("180.0") @JsonAlias("longitude") Double lng) {
}
