package com.tomatolive.eval.api;

import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.common.api.ApiErrorResponse;
import com.tomatolive.eval.service.EvalActorService;

@RestController
@RequestMapping("/api/eval")
public class EvalActorsController {

	private final EvalActorService evalActorService;
	private final boolean enabled;

	public EvalActorsController(
			EvalActorService evalActorService,
			@Value("${app.eval.enabled:false}") boolean enabled) {
		this.evalActorService = evalActorService;
		this.enabled = enabled;
	}

	@PostMapping("/actors")
	public ResponseEntity<?> createActors(@Valid @RequestBody EvalActorsRequest request) {
		if (!enabled) {
			return ResponseEntity.status(HttpStatus.NOT_FOUND)
					.body(ApiErrorResponse.of("not_found", "Resource not found"));
		}
		return ResponseEntity.ok(evalActorService.create(request));
	}
}
