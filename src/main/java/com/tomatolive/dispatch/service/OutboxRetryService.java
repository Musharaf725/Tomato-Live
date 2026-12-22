package com.tomatolive.dispatch.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.dispatch.repo.OutboxRepository;

@Service
public class OutboxRetryService {

	private final OutboxRepository outboxRepository;

	public OutboxRetryService(OutboxRepository outboxRepository) {
		this.outboxRepository = outboxRepository;
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void scheduleRetry(long eventId) {
		outboxRepository.scheduleRetry(eventId);
	}
}
