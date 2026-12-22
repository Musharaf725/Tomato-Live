package com.tomatolive.dispatch.service;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import com.tomatolive.dispatch.repo.DispatchRepository;

@Component
@ConditionalOnProperty(
		name = "app.dispatch.schedulers-enabled",
		havingValue = "true",
		matchIfMissing = true)
public class DispatchScheduler {

	private static final Logger LOGGER = LoggerFactory.getLogger(DispatchScheduler.class);
	private static final int BATCH_SIZE = 100;

	private final OutboxProcessor outboxProcessor;
	private final OutboxRetryService outboxRetryService;
	private final DispatchLifecycleService lifecycleService;
	private final DispatchRepository dispatchRepository;
	private final DispatchService dispatchService;

	public DispatchScheduler(
			OutboxProcessor outboxProcessor,
			OutboxRetryService outboxRetryService,
			DispatchLifecycleService lifecycleService,
			DispatchRepository dispatchRepository,
			DispatchService dispatchService) {
		this.outboxProcessor = outboxProcessor;
		this.outboxRetryService = outboxRetryService;
		this.lifecycleService = lifecycleService;
		this.dispatchRepository = dispatchRepository;
		this.dispatchService = dispatchService;
	}

	@Scheduled(fixedDelayString = "${app.dispatch.poll-ms:500}")
	public void processOutbox() {
		for (int index = 0; index < BATCH_SIZE; index++) {
			try {
				if (!outboxProcessor.processNext()) {
					return;
				}
			} catch (OutboxEventFailure failure) {
				outboxRetryService.scheduleRetry(failure.getEventId());
				LOGGER.error("Outbox event {} failed and was scheduled for retry",
						failure.getEventId(), failure.getCause());
			}
		}
	}

	@Scheduled(fixedDelay = 1000)
	public void expireOffers() {
		lifecycleService.expirePendingOffers(BATCH_SIZE);
	}

	@Scheduled(fixedDelay = 5000)
	public void offlineRiders() {
		lifecycleService.markOfflineAndCancelPendingOffers();
	}

	@Scheduled(fixedDelay = 3000)
	public void redispatchStuckOrders() {
		List<UUID> stuckOrders = dispatchRepository.findStuckReadyOrders(BATCH_SIZE);
		for (UUID orderId : stuckOrders) {
			dispatchService.dispatch(orderId);
		}
	}
}
