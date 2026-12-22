package com.tomatolive.dispatch.service;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.dispatch.repo.DispatchRepository;
import com.tomatolive.dispatch.repo.DispatchRepository.OfferRecord;

@Service
public class DispatchLifecycleService {

	private final DispatchRepository dispatchRepository;
	private final int locationOfflineSeconds;

	public DispatchLifecycleService(
			DispatchRepository dispatchRepository,
			@Value("${app.dispatch.location-offline-seconds:60}") int locationOfflineSeconds) {
		this.dispatchRepository = dispatchRepository;
		this.locationOfflineSeconds = locationOfflineSeconds;
	}

	@Transactional
	public int expirePendingOffers(int batchSize) {
		List<OfferRecord> expired = dispatchRepository.findExpiredPendingOffers(batchSize);
		Map<UUID, Integer> releases = new TreeMap<>();
		for (OfferRecord offer : expired) {
			if (dispatchRepository.expirePendingOffer(offer.id()) == 1) {
				releases.merge(offer.riderId(), 1, Integer::sum);
				dispatchRepository.enqueueReadyOrder(offer.orderId());
			}
		}
		releaseCapacity(releases);
		return expired.size();
	}

	@Transactional
	public int markOfflineAndCancelPendingOffers() {
		List<UUID> offlineRiders = dispatchRepository.markOfflineLocations(locationOfflineSeconds);
		Map<UUID, Integer> releases = new TreeMap<>();
		for (UUID riderId : offlineRiders) {
			for (OfferRecord offer : dispatchRepository.findPendingOffersForRider(riderId)) {
				if (dispatchRepository.cancelOffer(offer.id()) == 1) {
					releases.merge(riderId, 1, Integer::sum);
					dispatchRepository.enqueueReadyOrder(offer.orderId());
				}
			}
		}
		releaseCapacity(releases);
		return offlineRiders.size();
	}

	@Transactional
	public int cancelLiveOffersForOrder(UUID orderId) {
		List<OfferRecord> liveOffers = dispatchRepository.findLiveOffersForOrder(orderId);
		Map<UUID, Integer> releases = new TreeMap<>();
		for (OfferRecord offer : liveOffers) {
			if (dispatchRepository.cancelOffer(offer.id()) == 1) {
				releases.merge(offer.riderId(), 1, Integer::sum);
			}
		}
		releaseCapacity(releases);
		return liveOffers.size();
	}

	@Transactional
	public void releaseCapacityForDeliveredOrder(UUID orderId, UUID riderId) {
		if (riderId != null && dispatchRepository.hasAcceptedOffer(orderId, riderId)) {
			dispatchRepository.releaseCapacity(riderId, 1);
		}
	}

	private void releaseCapacity(Map<UUID, Integer> releases) {
		releases.forEach(dispatchRepository::releaseCapacity);
	}
}
