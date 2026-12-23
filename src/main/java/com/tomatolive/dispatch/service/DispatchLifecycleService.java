package com.tomatolive.dispatch.service;

import java.util.Comparator;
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
		List<UUID> expiredOrders = dispatchRepository.findExpiredOrderIds(batchSize);
		Map<UUID, Integer> releases = new TreeMap<>();
		int expiredCount = 0;
		for (UUID orderId : expiredOrders) {
			if (dispatchRepository.lockOrderForOffer(orderId) == null) {
				continue;
			}
			for (OfferRecord offer : dispatchRepository.findExpiredPendingOffersForOrder(orderId)) {
				if (dispatchRepository.expirePendingOffer(offer.id()) == 1) {
					expiredCount++;
					releases.merge(offer.riderId(), 1, Integer::sum);
					dispatchRepository.enqueueReadyOrder(offer.orderId());
				}
			}
		}
		releaseCapacity(releases);
		return expiredCount;
	}

	@Transactional
	public int markOfflineAndCancelPendingOffers() {
		List<UUID> offlineRiders = dispatchRepository.markOfflineLocations(locationOfflineSeconds);
		List<OfferRecord> candidates = offlineRiders.stream()
				.flatMap(riderId -> dispatchRepository.findPendingOffersForRider(riderId).stream())
				.sorted(Comparator.comparing(OfferRecord::orderId).thenComparing(OfferRecord::riderId))
				.toList();
		Map<UUID, Integer> releases = new TreeMap<>();
		for (OfferRecord candidate : candidates) {
			if (dispatchRepository.lockOrderForOffer(candidate.orderId()) == null) {
				continue;
			}
			OfferRecord offer = dispatchRepository.findPendingOfferForOrderAndRider(
					candidate.orderId(), candidate.riderId());
			if (offer != null && dispatchRepository.cancelOffer(offer.id()) == 1) {
				releases.merge(candidate.riderId(), 1, Integer::sum);
				dispatchRepository.enqueueReadyOrder(offer.orderId());
			}
		}
		releaseCapacity(releases);
		return offlineRiders.size();
	}

	@Transactional
	public int cancelLiveOffersForOrder(UUID orderId) {
		if (dispatchRepository.lockOrderForOffer(orderId) == null) {
			return 0;
		}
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
		if (riderId == null || dispatchRepository.lockOrderForOffer(orderId) == null) {
			return;
		}
		boolean accepted = dispatchRepository.findLiveOffersForOrder(orderId).stream()
				.anyMatch(offer -> offer.riderId().equals(riderId) && "ACCEPTED".equals(offer.status()));
		if (accepted) {
			dispatchRepository.releaseCapacity(riderId, 1);
		}
	}

	private void releaseCapacity(Map<UUID, Integer> releases) {
		releases.forEach(dispatchRepository::releaseCapacity);
	}
}
