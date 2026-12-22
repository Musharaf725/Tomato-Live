package com.tomatolive.orders.api;

import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.orders.service.OrderService;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

	private final OrderService orderService;

	public OrderController(OrderService orderService) {
		this.orderService = orderService;
	}

	@PostMapping
	public ResponseEntity<OrderResponse> create(
			@AuthenticationPrincipal Jwt jwt,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@Valid @RequestBody CreateOrderRequest request) {
		if (!jwt.getClaimAsStringList("roles").contains("CUSTOMER")) {
			throw new AccessDeniedException("Only customers can create orders");
		}
		if (idempotencyKey == null || idempotencyKey.isBlank()) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "MISSING_IDEMPOTENCY_KEY",
					"Idempotency-Key header is required");
		}
		if (idempotencyKey.length() > 255) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
					"Idempotency-Key must not exceed 255 characters");
		}

		OrderService.CreatedOrder created = orderService.create(
				userId(jwt), idempotencyKey, request);
		ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.CREATED);
		if (created.replay()) {
			response.header("Idempotent-Replay", "true");
		}
		return response.body(created.order());
	}

	@PostMapping("/{id}/status")
	public OrderResponse updateStatus(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			@Valid @RequestBody UpdateOrderStatusRequest request) {
		return orderService.updateStatus(id, userId(jwt), isAdmin(jwt), request.status());
	}

	@GetMapping("/{id}")
	public OrderDetailsResponse get(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id) {
		return orderService.get(id, userId(jwt), isAdmin(jwt));
	}

	private UUID userId(Jwt jwt) {
		return UUID.fromString(jwt.getSubject());
	}

	private boolean isAdmin(Jwt jwt) {
		return jwt.getClaimAsStringList("roles").contains("ADMIN");
	}
}
