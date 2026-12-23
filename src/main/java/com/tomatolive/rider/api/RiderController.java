package com.tomatolive.rider.api;

import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.dispatch.service.RiderLocationService;
import com.tomatolive.dispatch.service.RiderOfferService;
import com.tomatolive.rider.api.RiderOfferResponse.Offer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/riders/{id}")
@Tag(name = "Riders")
public class RiderController {

	private final RiderLocationService locationService;
	private final RiderOfferService offerService;

	public RiderController(RiderLocationService locationService, RiderOfferService offerService) {
		this.locationService = locationService;
		this.offerService = offerService;
	}

	@PostMapping("/location")
	@Operation(summary = "Update a rider's current location",
			description = "Allowed to the RIDER whose ID is in the path or an ADMIN. Stores the latest coordinates and marks the rider online.",
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Location accepted",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = RiderLocationResponse.class),
					examples = @ExampleObject(value = "{\"status\":\"ok\"}")))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = RiderLocationRequest.class),
					examples = @ExampleObject(value = "{\"lat\":37.7749,\"lng\":-122.4194}")))
	public RiderLocationResponse updateLocation(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			@Valid @RequestBody RiderLocationRequest request) {
		requireSelfRiderOrAdmin(jwt, id);
		locationService.update(id, request.lat(), request.lng());
		return new RiderLocationResponse("ok");
	}

	@GetMapping("/offers")
	@Operation(summary = "List pending rider offers",
			description = "Allowed to the RIDER whose ID is in the path or an ADMIN. Returns only offers that are pending and not expired.",
			tags = {"Dispatch"},
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Current offers",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = RiderOfferResponse.class),
					examples = @ExampleObject(value = "{\"offers\":[{\"offer_id\":\"cccccccc-dddd-4eee-8fff-000000000001\",\"order_id\":\"11111111-2222-4333-8444-555555555555\"}]}")))
	public RiderOfferResponse getOffers(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id) {
		requireSelfRiderOrAdmin(jwt, id);
		return new RiderOfferResponse(offerService.pendingOffers(id).stream()
				.map(offer -> new Offer(offer.offerId(), offer.orderId()))
				.toList());
	}

	@PostMapping("/offers/{offerId}/accept")
	@Operation(summary = "Accept a dispatch offer",
			description = "RIDER whose ID is in the path only. The offer must still be pending and unexpired. A successful response assigns the order; repeating an already successful acceptance is idempotent. Expired, cancelled, or otherwise non-pending offers return 409.",
			tags = {"Dispatch"},
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Offer accepted",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = RiderOfferActionResponse.class),
					examples = @ExampleObject(value = "{\"status\":\"accepted\"}")))
	public RiderOfferActionResponse acceptOffer(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			@PathVariable UUID offerId) {
		requireSelfRider(jwt, id);
		offerService.accept(id, offerId);
		return new RiderOfferActionResponse("accepted");
	}

	@PostMapping("/offers/{offerId}/reject")
	@Operation(summary = "Reject a dispatch offer",
			description = "RIDER whose ID is in the path only. Rejecting releases reserved capacity and schedules the READY order for another dispatch attempt.",
			tags = {"Dispatch"},
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Offer rejected",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = RiderOfferActionResponse.class),
					examples = @ExampleObject(value = "{\"status\":\"rejected\"}")))
	public RiderOfferActionResponse rejectOffer(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			@PathVariable UUID offerId) {
		requireSelfRider(jwt, id);
		offerService.reject(id, offerId);
		return new RiderOfferActionResponse("rejected");
	}

	private void requireSelfRiderOrAdmin(Jwt jwt, UUID riderId) {
		if (hasRole(jwt, "ADMIN")) {
			return;
		}
		requireSelfRider(jwt, riderId);
	}

	private void requireSelfRider(Jwt jwt, UUID riderId) {
		if (!hasRole(jwt, "RIDER") || !riderId.toString().equals(jwt.getSubject())) {
			throw new AccessDeniedException("Only the rider can use this endpoint");
		}
	}

	private boolean hasRole(Jwt jwt, String role) {
		if (jwt.getClaimAsStringList("roles") == null) {
			throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Access is denied");
		}
		return jwt.getClaimAsStringList("roles").contains(role);
	}
}
