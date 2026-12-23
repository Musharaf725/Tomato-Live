package com.tomatolive.tracking.api;

import java.util.UUID;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.tomatolive.tracking.service.TrackingService;

@RestController
@RequestMapping("/api/orders/{id}/track")
public class OrderTrackingController {

	private final TrackingService trackingService;

	public OrderTrackingController(TrackingService trackingService) {
		this.trackingService = trackingService;
	}

	@GetMapping(produces = "text/event-stream")
	public SseEmitter track(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			HttpServletResponse response) {
		response.setHeader("X-Accel-Buffering", "no");
		return trackingService.subscribe(
				id,
				UUID.fromString(jwt.getSubject()),
				jwt.getClaimAsStringList("roles").contains("ADMIN"));
	}
}
