package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.tomatolive.auth.service.AuthService;
import com.tomatolive.tracking.api.OrderTrackingController;
import com.tomatolive.tracking.service.TrackingService;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class DeploymentReadinessTests {

	private static final String SEEDED_ADMIN_EMAIL = "phase-six-seed@example.test";
	private static final String SEEDED_ADMIN_PASSWORD = "phase-six-initial-password";
	private static final HttpClient HTTP = HttpClient.newHttpClient();

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("app.admin.email", () -> SEEDED_ADMIN_EMAIL);
		registry.add("app.admin.password", () -> SEEDED_ADMIN_PASSWORD);
		registry.add("app.eval.enabled", () -> true);
		registry.add("app.dispatch.schedulers-enabled", () -> false);
	}

	@LocalServerPort
	private int port;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private AuthService authService;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void healthIsPublicAndShowsDatabaseComponentWithoutDetails() throws Exception {
		HttpResponse<String> response = get("/actuator/health");
		assertEquals(200, response.statusCode());
		assertTrue(response.body().contains("\"db\":{\"status\":\"UP\"}"), response.body());
		assertFalse(response.body().toLowerCase().contains("jdbc"));
		assertFalse(response.body().toLowerCase().contains("username"));
		assertFalse(response.body().toLowerCase().contains("password"));
	}

	@Test
	void docsArePublic() throws Exception {
		HttpResponse<String> response = get("/docs");
		assertTrue(response.statusCode() >= 200 && response.statusCode() < 400);
	}

	@Test
	void openApiDocumentIncludesSecurityEndpointContractsAndErrors() throws Exception {
		HttpResponse<String> response = get("/v3/api-docs");
		assertEquals(200, response.statusCode(), response.body());
		assertTrue(response.body().contains("\"title\":\"Tomato Live API\""));
		assertTrue(response.body().contains("\"bearerAuth\""));
		assertTrue(response.body().contains("\"/api/orders\""));
		assertTrue(response.body().contains("Idempotent-Replay"));
		assertTrue(response.body().contains("X-Signature"));
		assertTrue(response.body().contains("\"text/event-stream\""));
		assertTrue(response.body().contains("OFFER_EXPIRED"));
		assertTrue(response.body().contains("\"ApiErrorResponse\""));
		assertTrue(response.body().contains("\"Eval\""));
		for (String status : List.of("400", "401", "403", "404", "409", "422")) {
			assertTrue(response.body().contains("\"" + status + "\""), "Missing documented HTTP " + status);
		}
		for (String tag : List.of("Auth", "Orders", "Riders", "Dispatch", "Tracking", "Payments", "Support")) {
			assertTrue(response.body().contains("\"name\":\"" + tag + "\""), "Missing OpenAPI tag " + tag);
		}
	}

	@Test
	void evalActorsSeedFreshOnlineRiderLocations() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/eval/actors"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("""
						{"riders":3,"restaurants":1,"customers":1,
						 "near":{"lat":37.7749,"lng":-122.4194},"rider_capacity":2}
						"""))
				.build();
		HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
		assertEquals(200, response.statusCode(), response.body());
		JsonNode riders = objectMapper.readTree(response.body()).path("riders");
		for (JsonNode rider : riders) {
			UUID riderId = UUID.fromString(rider.path("id").asString());
			assertEquals(1, jdbcTemplate.queryForObject("""
					SELECT count(*) FROM rider_locations
					WHERE rider_id = ? AND online = TRUE
						AND updated_at > CURRENT_TIMESTAMP - INTERVAL '60 seconds'
					""", Integer.class, riderId));
		}
	}

	@Test
	void adminSeedingDoesNotChangeAnExistingAdminPassword() {
		String originalHash = jdbcTemplate.queryForObject(
				"SELECT password_hash FROM users WHERE email = ?", String.class, SEEDED_ADMIN_EMAIL);

		authService.ensureAdmin(SEEDED_ADMIN_EMAIL, "different-password-on-restart");

		String hashAfterRestart = jdbcTemplate.queryForObject(
				"SELECT password_hash FROM users WHERE email = ?", String.class, SEEDED_ADMIN_EMAIL);
		assertEquals(originalHash, hashAfterRestart);
	}

	@Test
	void trackingControllerDisablesProxyBuffering() {
		TrackingService trackingService = mock(TrackingService.class);
		when(trackingService.subscribe(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(new SseEmitter());
		OrderTrackingController controller = new OrderTrackingController(trackingService);
		HttpServletResponse response = new org.springframework.mock.web.MockHttpServletResponse();
		Instant now = Instant.now();
		Jwt jwt = Jwt.withTokenValue("token")
				.header("alg", "HS256")
				.subject(UUID.randomUUID().toString())
				.issuedAt(now)
				.expiresAt(now.plusSeconds(60))
				.claim("roles", List.of("CUSTOMER"))
				.build();

		controller.track(jwt, UUID.randomUUID(), response);

		assertEquals("no", response.getHeader("X-Accel-Buffering"));
	}

	private HttpResponse<String> get(String path) throws Exception {
		return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
				.GET().build(), HttpResponse.BodyHandlers.ofString());
	}
}
