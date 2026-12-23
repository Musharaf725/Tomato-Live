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

@RestController
public class SupportController {

	private final SupportAssistantService assistantService;
	private final SupportToolService toolService;

	public SupportController(SupportAssistantService assistantService, SupportToolService toolService) {
		this.assistantService = assistantService;
		this.toolService = toolService;
	}

	@PostMapping("/api/support/ask")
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
