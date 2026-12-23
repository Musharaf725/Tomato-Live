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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders")
public class OrderController {

	private final OrderService orderService;

	public OrderController(OrderService orderService) {
		this.orderService = orderService;
	}

	@PostMapping
	@Operation(summary = "Create an order",
			description = "CUSTOMER only. The server calculates the total. Reusing the same key and request returns the original order with Idempotent-Replay: true; using the key with a different request returns 422.",
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "201", description = "Order created or replayed",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = OrderResponse.class),
					examples = @ExampleObject(value = "{\"id\":\"11111111-2222-4333-8444-555555555555\",\"status\":\"PLACED\",\"total\":24.50}")))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = CreateOrderRequest.class),
					examples = @ExampleObject(value = "{\"restaurant_id\":\"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee\",\"items\":[{\"name\":\"Tomato pasta\",\"quantity\":2,\"unit_price\":12.25}],\"delivery_lat\":37.7749,\"delivery_lng\":-122.4194}")))
	public ResponseEntity<OrderResponse> create(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(name = "Idempotency-Key", in = io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,
					required = true,
					description = "Required unique key, max 255 characters. Same key and same body replays the original 201 response and sets Idempotent-Replay: true; a different body returns 422 IDEMPOTENCY_KEY_REUSED.",
					example = "order-create-unique-key-001")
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
	@Operation(summary = "Change an order status",
			description = "Role and ownership rules: the restaurant owner or ADMIN may change PLACED to ACCEPTED only after payment, and ACCEPTED to READY; the assigned RIDER or ADMIN may change READY to PICKED_UP and PICKED_UP to DELIVERED. A CUSTOMER may cancel their PLACED or ACCEPTED order. The restaurant owner or ADMIN may cancel PLACED, ACCEPTED, or READY orders. Repeating the current status is a 200 no-op.",
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Order state returned",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = OrderResponse.class),
					examples = @ExampleObject(value = "{\"id\":\"11111111-2222-4333-8444-555555555555\",\"status\":\"READY\",\"total\":24.50}")))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = UpdateOrderStatusRequest.class),
					examples = @ExampleObject(value = "{\"status\":\"READY\"}")))
	public OrderResponse updateStatus(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			@Valid @RequestBody UpdateOrderStatusRequest request) {
		return orderService.updateStatus(id, userId(jwt), isAdmin(jwt), request.status());
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get order details",
			description = "Allowed to the customer owner, restaurant owner, assigned rider, or ADMIN. Includes order items, payment status, assigned rider, and nullable ETA.",
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Order details",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = OrderDetailsResponse.class),
					examples = @ExampleObject(value = "{\"id\":\"11111111-2222-4333-8444-555555555555\",\"status\":\"READY\",\"total\":24.50,\"payment_status\":\"PAID\",\"restaurant_id\":\"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee\",\"customer_id\":\"bbbbbbbb-cccc-4ddd-8eee-ffffffffffff\",\"rider_id\":null,\"eta_seconds\":null,\"items\":[{\"name\":\"Tomato pasta\",\"quantity\":2,\"unit_price\":12.25}]}")))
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
