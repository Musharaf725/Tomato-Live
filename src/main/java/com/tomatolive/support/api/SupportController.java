package com.tomatolive.support.api;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.support.domain.DelayReason;
import com.tomatolive.support.service.SupportAssistantService;
import com.tomatolive.support.service.SupportToolService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "Support")
public class SupportController {

	private final SupportAssistantService assistantService;
	private final SupportToolService toolService;

	public SupportController(SupportAssistantService assistantService, SupportToolService toolService) {
		this.assistantService = assistantService;
		this.toolService = toolService;
	}

	@PostMapping("/api/support/ask")
	@Operation(summary = "Ask order support",
			description = "CUSTOMER may ask about their own orders; ADMIN may ask about any order. If order_id is omitted, the customer's most recent active order is used when available. Answers use support-tool results; mode is llm or fallback.",
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Grounded support answer or a clear fallback answer",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = SupportAskResponse.class),
					examples = @ExampleObject(value = "{\"answer\":\"Your order is READY. The current ETA is 420 seconds.\",\"order_id\":\"11111111-2222-4333-8444-555555555555\",\"grounded\":true,\"delay_reason\":\"NOT_DELAYED\",\"sources\":[{\"tool\":\"get_order_status\",\"order_id\":\"11111111-2222-4333-8444-555555555555\"},{\"tool\":\"get_rider_tracking\",\"order_id\":\"11111111-2222-4333-8444-555555555555\"}],\"mode\":\"fallback\"}")))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = SupportAskRequest.class),
					examples = @ExampleObject(value = "{\"question\":\"Where is my order?\",\"order_id\":\"11111111-2222-4333-8444-555555555555\"}")))
	public SupportAskResponse ask(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody SupportAskRequest request) {
		List<String> roles = jwt.getClaimAsStringList("roles");
		if (!roles.contains("CUSTOMER") && !roles.contains("ADMIN")) {
			throw new AccessDeniedException("Only customers and admins may use order support");
		}
		return assistantService.ask(request, caller(jwt, roles));
	}

	@GetMapping("/api/admin/support/delays")
	@Operation(summary = "List delayed active orders",
			description = "ADMIN only. Returns delayed active orders with deterministic delay reasons and evidence, plus a count for every DelayReason.",
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Delayed orders and reason counts",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = AdminDelayReport.class),
					examples = @ExampleObject(value = "{\"orders\":[{\"order_id\":\"11111111-2222-4333-8444-555555555555\",\"status\":\"READY\",\"delay_reason\":\"NO_RIDER_AVAILABLE\",\"evidence\":\"READY for 180 seconds without an accepted rider\",\"ageSeconds\":180}],\"summary\":{\"NOT_DELAYED\":0,\"PAYMENT_PENDING\":0,\"RESTAURANT_PREPARING_SLOW\":0,\"NO_RIDER_AVAILABLE\":1,\"RIDER_OFFERS_EXPIRED\":0,\"RIDER_TRAVEL_DELAY\":0,\"RIDER_OFFLINE\":0,\"CANCELLED_ORDER\":0,\"UNKNOWN\":0}}")))
	public AdminDelayReport delayedOrders(@AuthenticationPrincipal Jwt jwt) {
		List<String> roles = jwt.getClaimAsStringList("roles");
		if (!roles.contains("ADMIN")) {
			throw new AccessDeniedException("Only admins may view delayed orders");
		}
		SupportToolService.AdminDelayResult result = toolService.delayedOrders(Instant.now());
		Map<DelayReason, Long> summary = new EnumMap<>(DelayReason.class);
		for (DelayReason reason : DelayReason.values()) {
			summary.put(reason, 0L);
		}
		List<AdminDelayReport.DelayedOrder> orders = result.orders().stream()
				.map(order -> {
					summary.compute(order.reason(), (reason, count) -> count == null ? 1 : count + 1);
					return new AdminDelayReport.DelayedOrder(
							order.orderId(), order.status(), order.reason(), order.evidence(), order.ageSeconds());
				})
				.toList();
		return new AdminDelayReport(orders, summary);
	}

	private SupportToolService.Caller caller(Jwt jwt, List<String> roles) {
		try {
			return new SupportToolService.Caller(UUID.fromString(jwt.getSubject()), roles);
		} catch (IllegalArgumentException exception) {
			throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Access is denied");
		}
	}
}
