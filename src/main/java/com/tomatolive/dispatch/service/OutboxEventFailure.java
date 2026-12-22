package com.tomatolive.dispatch.service;

public class OutboxEventFailure extends RuntimeException {

	private final long eventId;

	public OutboxEventFailure(long eventId, RuntimeException cause) {
		super("Outbox event processing failed: " + eventId, cause);
		this.eventId = eventId;
	}

	public long getEventId() {
		return eventId;
	}
}
