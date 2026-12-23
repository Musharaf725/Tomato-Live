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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/eval")
@Tag(name = "Eval")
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
	@Operation(summary = "Create test actors",
			description = "TEST-ONLY hook. Public only so automated evaluators can obtain actor JWTs. Available only when EVAL_ENABLED=true; otherwise returns 404. Creates at most 500 actors per requested type near the supplied coordinates.",
			security = {})
	@ApiResponse(responseCode = "200", description = "Test actor accounts and tokens",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = EvalActorsResponse.class),
					examples = @ExampleObject(value = "{\"riders\":[{\"id\":\"cccccccc-dddd-4eee-8fff-000000000001\",\"token\":\"<jwt>\",\"capacity\":2}],\"restaurants\":[{\"id\":\"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee\",\"token\":\"<jwt>\"}],\"customers\":[{\"id\":\"bbbbbbbb-cccc-4ddd-8eee-ffffffffffff\",\"token\":\"<jwt>\"}]}")))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = EvalActorsRequest.class),
					examples = @ExampleObject(value = "{\"riders\":1,\"restaurants\":1,\"customers\":1,\"near\":{\"lat\":37.7749,\"lng\":-122.4194},\"rider_capacity\":2}")))
	public ResponseEntity<?> createActors(@Valid @RequestBody EvalActorsRequest request) {
		if (!enabled) {
			return ResponseEntity.status(HttpStatus.NOT_FOUND)
					.body(ApiErrorResponse.of("not_found", "Resource not found"));
		}
		return ResponseEntity.ok(evalActorService.create(request));
	}
}
