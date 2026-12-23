package com.tomatolive.auth.api;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.auth.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Auth")
public class AuthController {

	private final AuthService authService;

	public AuthController(AuthService authService) {
		this.authService = authService;
	}

	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	@Operation(summary = "Register a customer, restaurant, or rider",
			description = "Public endpoint. Creates an account with the requested non-admin role and returns an HS256 JWT.",
			security = {})
	@ApiResponse(responseCode = "201", description = "Account created",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = AuthResponse.class),
					examples = @ExampleObject(value = "{\"id\":\"8d24de67-8fb0-4b54-a465-b2337a117a53\",\"email\":\"customer@example.test\",\"role\":\"CUSTOMER\",\"token\":\"<jwt>\"}")))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			description = "Registration fields. RIDER may also provide capacity and coordinates; RESTAURANT may provide coordinates.",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = RegisterRequest.class),
					examples = @ExampleObject(value = "{\"email\":\"customer@example.test\",\"password\":\"<password>\",\"role\":\"CUSTOMER\"}")))
	public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
		return authService.register(request);
	}

	@PostMapping("/login")
	@Operation(summary = "Log in",
			description = "Public endpoint. Returns a JWT for a registered account.")
	@ApiResponse(responseCode = "200", description = "Login succeeded",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = AuthResponse.class),
					examples = @ExampleObject(value = "{\"id\":\"8d24de67-8fb0-4b54-a465-b2337a117a53\",\"email\":\"customer@example.test\",\"role\":\"CUSTOMER\",\"token\":\"<jwt>\"}")))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = LoginRequest.class),
					examples = @ExampleObject(value = "{\"email\":\"customer@example.test\",\"password\":\"<password>\"}")))
	public AuthResponse login(@Valid @RequestBody LoginRequest request) {
		return authService.login(request);
	}

	@GetMapping("/me")
	@Operation(summary = "Get the current identity",
			description = "Allowed for any authenticated account. Returns the subject, email, and role claims.",
			security = @SecurityRequirement(name = "bearerAuth"))
	@ApiResponse(responseCode = "200", description = "Current account",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = CurrentUserResponse.class),
					examples = @ExampleObject(value = "{\"id\":\"8d24de67-8fb0-4b54-a465-b2337a117a53\",\"email\":\"customer@example.test\",\"roles\":[\"CUSTOMER\"]}")))
	public CurrentUserResponse currentUser(@AuthenticationPrincipal Jwt jwt) {
		return new CurrentUserResponse(
				java.util.UUID.fromString(jwt.getSubject()),
				jwt.getClaimAsString("email"),
				jwt.getClaimAsStringList("roles"));
	}
}
