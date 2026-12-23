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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/orders/{id}/track")
@Tag(name = "Tracking")
public class OrderTrackingController {

	private final TrackingService trackingService;

	public OrderTrackingController(TrackingService trackingService) {
		this.trackingService = trackingService;
	}

	@GetMapping(produces = "text/event-stream")
	@Operation(summary = "Subscribe to live order tracking",
			description = """
					Allowed to the customer owner, restaurant owner, assigned rider, or ADMIN, same as GET /api/orders/{id}.
					Authenticates with Authorization: Bearer <JWT>; browser EventSource clients may instead use ?access_token=<JWT>.
					The first event is snapshot. Subsequent event names and JSON data:
					- snapshot: {order_id, status, rider: {id, lat, lng} | null, eta_seconds}
					- status: {order_id, status, at}
					- location: {order_id, rider_id, lat, lng, eta_seconds, at}
					- eta: {order_id, eta_seconds, at} (sent when ETA changes)
					Each event has a monotonically increasing SSE id. A heartbeat comment is sent every 15 seconds.
					The stream closes after the final status event for DELIVERED or CANCELLED.
					""",
			parameters = @Parameter(name = "access_token",
					in = io.swagger.v3.oas.annotations.enums.ParameterIn.QUERY,
					description = "Optional JWT for browser EventSource clients; use Authorization header where possible."),
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Server-sent tracking event stream",
			content = @Content(mediaType = "text/event-stream",
					schema = @Schema(type = "string"),
					examples = @ExampleObject(value = "id: 1\nevent: snapshot\ndata: {\"order_id\":\"11111111-2222-4333-8444-555555555555\",\"status\":\"READY\",\"rider\":null,\"eta_seconds\":null}\n\n")))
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
