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

@RestController
@RequestMapping("/api/riders/{id}")
public class RiderController {

	private final RiderLocationService locationService;
	private final RiderOfferService offerService;

	public RiderController(RiderLocationService locationService, RiderOfferService offerService) {
		this.locationService = locationService;
		this.offerService = offerService;
	}

	@PostMapping("/location")
	public RiderLocationResponse updateLocation(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			@Valid @RequestBody RiderLocationRequest request) {
		requireSelfRiderOrAdmin(jwt, id);
		locationService.update(id, request.lat(), request.lng());
		return new RiderLocationResponse("ok");
	}

	@GetMapping("/offers")
	public RiderOfferResponse getOffers(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id) {
		requireSelfRiderOrAdmin(jwt, id);
		return new RiderOfferResponse(offerService.pendingOffers(id).stream()
				.map(offer -> new Offer(offer.offerId(), offer.orderId()))
				.toList());
	}

	@PostMapping("/offers/{offerId}/accept")
	public RiderOfferActionResponse acceptOffer(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable UUID id,
			@PathVariable UUID offerId) {
		requireSelfRider(jwt, id);
		offerService.accept(id, offerId);
		return new RiderOfferActionResponse("accepted");
	}

	@PostMapping("/offers/{offerId}/reject")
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
