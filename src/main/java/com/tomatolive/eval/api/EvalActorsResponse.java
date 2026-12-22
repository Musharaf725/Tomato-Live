package com.tomatolive.eval.api;

import java.util.List;
import java.util.UUID;

public record EvalActorsResponse(
		List<RiderActor> riders,
		List<BasicActor> restaurants,
		List<BasicActor> customers) {

	public record RiderActor(UUID id, String token, int capacity) {
	}

	public record BasicActor(UUID id, String token) {
	}
}
