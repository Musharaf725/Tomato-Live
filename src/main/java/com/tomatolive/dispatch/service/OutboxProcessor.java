package com.tomatolive.dispatch.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.dispatch.repo.OutboxRepository;
import com.tomatolive.dispatch.repo.OutboxRepository.OutboxEvent;

@Service
public class OutboxProcessor {

	private final OutboxRepository outboxRepository;
	private final DispatchService dispatchService;
	private final DispatchLifecycleService lifecycleService;

	public OutboxProcessor(
			OutboxRepository outboxRepository,
			DispatchService dispatchService,
			DispatchLifecycleService lifecycleService) {
		this.outboxRepository = outboxRepository;
		this.dispatchService = dispatchService;
		this.lifecycleService = lifecycleService;
	}

	@Transactional
	public boolean processNext() {
		OutboxEvent event = outboxRepository.lockNextAvailable().orElse(null);
		if (event == null) {
			return false;
		}
		try {
			switch (event.type()) {
				case "ORDER_READY" -> dispatchService.dispatch(event.aggregateId());
				case "ORDER_CANCELLED" -> lifecycleService.cancelLiveOffersForOrder(event.aggregateId());
				default -> throw new IllegalStateException("Unsupported outbox event type: " + event.type());
			}
			outboxRepository.markProcessed(event.id());
			return true;
		} catch (RuntimeException exception) {
			throw new OutboxEventFailure(event.id(), exception);
		}
	}
}
