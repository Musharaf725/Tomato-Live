package com.tomatolive.dispatch.service;

import java.util.List;
import java.util.UUID;
import java.time.Instant;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.dispatch.repo.DispatchRepository;
import com.tomatolive.dispatch.repo.DispatchRepository.OfferRecord;
import com.tomatolive.dispatch.repo.DispatchRepository.OfferSummary;
import com.tomatolive.tracking.domain.TrackingEvents.RiderAssigned;

@Service
public class RiderOfferService {

	private final DispatchRepository dispatchRepository;
	private final ApplicationEventPublisher eventPublisher;

	public RiderOfferService(DispatchRepository dispatchRepository, ApplicationEventPublisher eventPublisher) {
		this.dispatchRepository = dispatchRepository;
		this.eventPublisher = eventPublisher;
	}

	@Transactional(readOnly = true)
	public List<OfferSummary> pendingOffers(UUID riderId) {
		return dispatchRepository.findRiderPendingOffers(riderId);
	}

	@Transactional
	public void accept(UUID riderId, UUID offerId) {
		OfferRecord offer = findOwnedOffer(riderId, offerId);
		if ("ACCEPTED".equals(offer.status())) {
			return;
		}
		var order = dispatchRepository.lockOrderForOffer(offer.orderId());
		offer = findOwnedOffer(riderId, offerId);
		if ("ACCEPTED".equals(offer.status())) {
			return;
		}
		if (order == null || !"READY".equals(order.status()) || order.riderId() != null) {
			throw new ApiException(HttpStatus.CONFLICT, "OFFER_CANCELLED",
					"The order is no longer ready for this offer");
		}
		if (dispatchRepository.acceptOffer(offerId, riderId) == 1) {
			if (dispatchRepository.assignOrderRider(offer.orderId(), riderId) != 1) {
				throw new ApiException(HttpStatus.CONFLICT, "OFFER_CANCELLED",
						"The order is no longer ready for this offer");
			}
			eventPublisher.publishEvent(new RiderAssigned(offer.orderId(), riderId, Instant.now()));
			return;
		}
		throw offerConflict(findOwnedOffer(riderId, offerId));
	}

	@Transactional
	public void reject(UUID riderId, UUID offerId) {
		OfferRecord offer = findOwnedOffer(riderId, offerId);
		if (dispatchRepository.lockOrderForOffer(offer.orderId()) == null) {
			throw offerConflict(offer);
		}
		offer = findOwnedOffer(riderId, offerId);
		if (dispatchRepository.rejectOffer(offerId, riderId) == 1) {
			dispatchRepository.releaseCapacity(riderId, 1);
			dispatchRepository.enqueueReadyOrder(offer.orderId());
			return;
		}
		throw offerConflict(findOwnedOffer(riderId, offerId));
	}

	private OfferRecord findOwnedOffer(UUID riderId, UUID offerId) {
		OfferRecord offer = dispatchRepository.findOffer(offerId, riderId);
		if (offer == null) {
			throw new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer was not found");
		}
		return offer;
	}

	private ApiException offerConflict(OfferRecord offer) {
		if ("PENDING".equals(offer.status()) && offer.pastDue()
				|| "EXPIRED".equals(offer.status())) {
			return new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED", "Offer has expired");
		}
		if ("CANCELLED".equals(offer.status())) {
			return new ApiException(HttpStatus.CONFLICT, "OFFER_CANCELLED", "Offer was cancelled");
		}
		return new ApiException(HttpStatus.CONFLICT, "OFFER_NOT_PENDING",
				"Offer is no longer pending");
	}
}
