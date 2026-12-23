package com.tomatolive;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;
import java.time.Duration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.auth.repo.UserAccountRepository;
import com.tomatolive.rider.repo.RiderProfileRepository;
import com.tomatolive.restaurant.repo.RestaurantProfileRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(PhaseOneIntegrationTests.AdminOnlyProbe.class)
class PhaseOneIntegrationTests {

	private static final String ADMIN_EMAIL = "phase1-admin-" + UUID.randomUUID() + "@example.test";
	private static final String ADMIN_PASSWORD = UUID.randomUUID().toString() + "aA1!";

	@DynamicPropertySource
	static void applicationProperties(DynamicPropertyRegistry registry) {
		registry.add("app.admin.email", () -> ADMIN_EMAIL);
		registry.add("app.admin.password", () -> ADMIN_PASSWORD);
		registry.add("app.eval.enabled", () -> true);
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private UserAccountRepository userRepository;

	@Autowired
	private RiderProfileRepository riderRepository;

	@Autowired
	private RestaurantProfileRepository restaurantRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtDecoder jwtDecoder;

	@Test
	void registersAndLogsInCustomerWithAUsableJwt() throws Exception {
		String email = "customer-" + UUID.randomUUID() + "@example.test";
		String password = "Customer-Password-123";
		String registration = objectMapper.writeValueAsString(Map.of(
				"email", email, "password", password, "role", "CUSTOMER"));

		MvcResult result = mockMvc.perform(post("/api/auth/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(registration))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.role").value("CUSTOMER"))
				.andExpect(jsonPath("$.token").isNotEmpty())
				.andReturn();
		String token = objectMapper.readTree(result.getResponse().getContentAsString())
				.get("token").asText();
		Jwt decoded = jwtDecoder.decode(token);
		org.junit.jupiter.api.Assertions.assertEquals(
				Duration.ofHours(24), Duration.between(decoded.getIssuedAt(), decoded.getExpiresAt()));

		mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.email").value(email))
				.andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
				.andExpect(header().doesNotExist("Set-Cookie"));

		mockMvc.perform(post("/api/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.token").isNotEmpty());
	}

	@Test
	void refusesAdminSelfRegistrationAndReportsDuplicateEmails() throws Exception {
		String password = "Customer-Password-123";
		String email = "duplicate-" + UUID.randomUUID() + "@example.test";
		String request = objectMapper.writeValueAsString(Map.of(
				"email", email, "password", password, "role", "CUSTOMER"));

		mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(request))
				.andExpect(status().isCreated());
		mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(request))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("email_in_use"))
				.andExpect(jsonPath("$.error.details").isMap());

		mockMvc.perform(post("/api/auth/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"email", "forbidden-admin@example.test",
								"password", password,
								"role", "ADMIN"))))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").exists());
	}

	@Test
	void createsRiderAndRestaurantProfilesAndStoresBcryptHashes() throws Exception {
		String riderEmail = "rider-" + UUID.randomUUID() + "@example.test";
		String riderPassword = "Rider-Password-123";
		MvcResult riderResult = mockMvc.perform(post("/api/auth/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"email", riderEmail, "password", riderPassword, "role", "RIDER",
								"capacity", 4, "lat", 37.7, "lng", -122.4))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.role").value("RIDER"))
				.andReturn();
		UUID riderId = UUID.fromString(objectMapper.readTree(riderResult.getResponse().getContentAsString())
				.get("id").asText());
		var rider = riderRepository.findById(riderId).orElseThrow();
		org.junit.jupiter.api.Assertions.assertEquals(4, rider.getCapacity());
		org.junit.jupiter.api.Assertions.assertEquals(0, rider.getActiveCount());
		org.junit.jupiter.api.Assertions.assertTrue(
				passwordEncoder.matches(riderPassword,
						userRepository.findById(riderId).orElseThrow().getPasswordHash()));

		String restaurantEmail = "restaurant-" + UUID.randomUUID() + "@example.test";
		MvcResult restaurantResult = mockMvc.perform(post("/api/auth/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"email", restaurantEmail,
								"password", "Restaurant-Password-123",
								"role", "RESTAURANT",
								"lat", 37.8,
								"lng", -122.5))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.role").value("RESTAURANT"))
				.andReturn();
		UUID restaurantId = UUID.fromString(
				objectMapper.readTree(restaurantResult.getResponse().getContentAsString()).get("id").asText());
		org.junit.jupiter.api.Assertions.assertTrue(restaurantRepository.existsById(restaurantId));
	}

	@Test
	void seededAdminCanLogInAndOnlyAdminCanAccessAdminRoutes() throws Exception {
		org.junit.jupiter.api.Assertions.assertTrue(userRepository.existsByEmail(ADMIN_EMAIL));
		String adminToken = login(ADMIN_EMAIL, ADMIN_PASSWORD);
		mockMvc.perform(get("/api/admin/test-only").header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isOk());

		String customerEmail = "role-check-" + UUID.randomUUID() + "@example.test";
		String customerRequest = objectMapper.writeValueAsString(Map.of(
				"email", customerEmail, "password", "Customer-Password-123", "role", "CUSTOMER"));
		MvcResult customerResult = mockMvc.perform(post("/api/auth/register")
						.contentType(MediaType.APPLICATION_JSON).content(customerRequest))
				.andExpect(status().isCreated())
				.andReturn();
		String customerToken = objectMapper.readTree(customerResult.getResponse().getContentAsString())
				.get("token").asText();

		mockMvc.perform(get("/api/admin/test-only").header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("forbidden"))
				.andExpect(jsonPath("$.error.details").isMap())
				.andExpect(jsonPath("$.trace").doesNotExist());
	}

	@Test
	void formatsUnauthenticatedAndInvalidCredentialErrorsWithoutStackTraces() throws Exception {
		mockMvc.perform(get("/api/auth/me"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.code").value("unauthorized"))
				.andExpect(jsonPath("$.error.message").isNotEmpty())
				.andExpect(jsonPath("$.error.details").isMap())
				.andExpect(jsonPath("$.trace").doesNotExist());

		mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer not-a-jwt"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.code").value("unauthorized"))
				.andExpect(jsonPath("$.error.details").isMap());

		mockMvc.perform(post("/api/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(
								Map.of("email", "unknown@example.test", "password", "wrong-password"))))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.code").value("invalid_credentials"))
				.andExpect(jsonPath("$.error.details").isMap())
				.andExpect(jsonPath("$.trace").doesNotExist());
	}

	@Test
	void rejectsMalformedRegistrationAndKeepsHealthPublic() throws Exception {
		mockMvc.perform(post("/api/auth/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"not-an-email","password":"short","role":"ADMIN"}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("validation_error"))
				.andExpect(jsonPath("$.error.details.fields").isMap())
				.andExpect(jsonPath("$.trace").doesNotExist());

		mockMvc.perform(get("/actuator/health"))
				.andExpect(result -> org.junit.jupiter.api.Assertions.assertTrue(
						result.getResponse().getStatus() != 401 && result.getResponse().getStatus() != 403));

		mockMvc.perform(post("/api/payments/webhook")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("MALFORMED_SIGNATURE"))
				.andExpect(jsonPath("$.error.details").isMap())
				.andExpect(jsonPath("$.trace").doesNotExist());

		String adminToken = login(ADMIN_EMAIL, ADMIN_PASSWORD);
		mockMvc.perform(get("/route-that-does-not-exist")
						.header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("not_found"))
				.andExpect(jsonPath("$.error.details").isMap())
				.andExpect(jsonPath("$.trace").doesNotExist());
	}

	@Test
	void evalActorsArePersistedWithRequestedRolesCapacityAndNearbyCoordinates() throws Exception {
		String body = """
				{"riders":2,"restaurants":1,"customers":1,"near":{"lat":37.7749,"lng":-122.4194},"rider_capacity":2}
				""";
		JsonNode first = objectMapper.readTree(mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());
		JsonNode second = objectMapper.readTree(mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString());

		org.junit.jupiter.api.Assertions.assertEquals(2, first.get("riders").size());
		org.junit.jupiter.api.Assertions.assertEquals(1, first.get("restaurants").size());
		org.junit.jupiter.api.Assertions.assertEquals(1, first.get("customers").size());
		org.junit.jupiter.api.Assertions.assertEquals(2, first.get("riders").get(0).get("capacity").asInt());
		org.junit.jupiter.api.Assertions.assertNotEquals(
				first.get("riders").get(0).get("id").asText(),
				second.get("riders").get(0).get("id").asText());

		UUID riderId = UUID.fromString(first.get("riders").get(0).get("id").asText());
		var rider = riderRepository.findById(riderId).orElseThrow();
		org.junit.jupiter.api.Assertions.assertEquals(0, rider.getActiveCount());
		org.junit.jupiter.api.Assertions.assertEquals(37.7749, rider.getLat());
		org.junit.jupiter.api.Assertions.assertEquals(-122.4194, rider.getLng());
		UUID restaurantId = UUID.fromString(first.get("restaurants").get(0).get("id").asText());
		org.junit.jupiter.api.Assertions.assertTrue(restaurantRepository.existsById(restaurantId));
	}

	@Test
	void validatesEvalActorLimitsAndExposesOpenApi() throws Exception {
		mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"riders":501,"restaurants":0,"customers":0,"near":{"lat":0,"lng":0},"rider_capacity":2}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("validation_error"))
				.andExpect(jsonPath("$.error.details.fields.riders").exists());

		mockMvc.perform(get("/docs"))
				.andExpect(status().is3xxRedirection())
				.andExpect(header().string("Location", containsString("swagger-ui")));
		mockMvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.openapi").exists());
	}

	private String login(String email, String password) throws Exception {
		String body = objectMapper.writeValueAsString(Map.of("email", email, "password", password));
		MvcResult result = mockMvc.perform(post("/api/auth/login")
						.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isOk())
				.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
	}

	@RestController
	static class AdminOnlyProbe {

		@GetMapping("/api/admin/test-only")
		String adminOnly() {
			return "ok";
		}
	}
}
