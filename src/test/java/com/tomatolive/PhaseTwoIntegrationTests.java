package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PhaseTwoIntegrationTests {

	private static final String WEBHOOK_SECRET = "phase-two-test-webhook-secret";

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("app.payments.webhook-secret", () -> WEBHOOK_SECRET);
		registry.add("app.eval.enabled", () -> false);
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private JwtEncoder jwtEncoder;

	@Test
	void createsExactlyOneOrderForTenConcurrentIdenticalRequestsAndRejectsChangedReplay() throws Exception {
		Actor customer = register("CUSTOMER");
		Actor restaurant = register("RESTAURANT");
		String key = UUID.randomUUID().toString();
		String body = orderBody(restaurant.id(), "12.30");
		ExecutorService executor = Executors.newFixedThreadPool(10);
		CountDownLatch ready = new CountDownLatch(10);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<CompletableFuture<MvcResult>> results = new ArrayList<>();
			for (int index = 0; index < 10; index++) {
				results.add(CompletableFuture.supplyAsync(() -> {
					ready.countDown();
					try {
						if (!start.await(10, TimeUnit.SECONDS)) {
							throw new IllegalStateException("Concurrent test did not start");
						}
						return mockMvc.perform(post("/api/orders")
										.header("Authorization", bearer(customer.token()))
										.header("Idempotency-Key", key)
										.contentType(MediaType.APPLICATION_JSON)
										.content(body))
								.andReturn();
					} catch (Exception exception) {
						throw new IllegalStateException(exception);
					}
				}, executor));
			}
			assertTrue(ready.await(10, TimeUnit.SECONDS));
			start.countDown();
			List<MvcResult> responses = results.stream().map(CompletableFuture::join).toList();
			List<String> ids = new ArrayList<>();
			int replayCount = 0;
			for (MvcResult response : responses) {
				assertEquals(201, response.getResponse().getStatus());
				JsonNode json = objectMapper.readTree(response.getResponse().getContentAsString());
				ids.add(json.get("id").asText());
				assertEquals("PLACED", json.get("status").asText());
				assertEquals(0, json.get("total").decimalValue().compareTo(new java.math.BigDecimal("12.30")));
				if ("true".equals(response.getResponse().getHeader("Idempotent-Replay"))) {
					replayCount++;
				}
			}
			assertEquals(1, ids.stream().distinct().count());
			assertEquals(9, replayCount);
			assertEquals(1, jdbcTemplate.queryForObject(
					"SELECT count(*) FROM orders WHERE id = ?", Integer.class, UUID.fromString(ids.get(0))));

			mockMvc.perform(post("/api/orders")
							.header("Authorization", bearer(customer.token()))
							.header("Idempotency-Key", key)
							.contentType(MediaType.APPLICATION_JSON)
							.content(orderBody(restaurant.id(), "12.31")))
					.andExpect(status().isUnprocessableEntity())
					.andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void acceptsDocumentedAliasesAndComputesTheOrderTotalOnTheServer() throws Exception {
		Actor customer = register("CUSTOMER");
		Actor restaurant = register("RESTAURANT");
		String body = """
				{"restaurantId":"%s","items":[
					{"name":"Soup","qty":2,"price":3.25},
					{"name":"Bread","quantity":1,"unit_price":1.00}
				],"deliveryLat":37.7,"deliveryLng":-122.4}
				""".formatted(restaurant.id());
		MvcResult result = mockMvc.perform(post("/api/orders")
						.header("Authorization", bearer(customer.token()))
						.header("Idempotency-Key", UUID.randomUUID().toString())
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.total").value(7.50))
				.andReturn();
		UUID orderId = UUID.fromString(
				objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
		assertEquals(2, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM order_items WHERE order_id = ?", Integer.class, orderId));

		mockMvc.perform(post("/api/orders")
						.header("Authorization", bearer(restaurant.token()))
						.header("Idempotency-Key", UUID.randomUUID().toString())
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("forbidden"));
	}

	@Test
	void validatesIdempotencyAndEnforcesOwnershipAndOrderTransitions() throws Exception {
		Actor customer = register("CUSTOMER");
		Actor restaurant = register("RESTAURANT");
		Actor rider = register("RIDER");
		Actor outsider = register("CUSTOMER");
		String adminToken = createAdminToken();
		UUID orderId = createOrder(customer, restaurant, UUID.randomUUID().toString(), "12.30");

		mockMvc.perform(post("/api/orders")
						.header("Authorization", bearer(customer.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content(orderBody(restaurant.id(), "12.30")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("MISSING_IDEMPOTENCY_KEY"));

		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(restaurant.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"ACCEPTED"}
								"""))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("PAYMENT_REQUIRED"));

		assertWebhook(orderId, "event-happy-" + UUID.randomUUID(), "12.30", "processed", 200);
		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(restaurant.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"ACCEPTED"}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ACCEPTED"));

		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(customer.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"READY"}
								"""))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("forbidden"));

		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(restaurant.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"READY"}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("READY"));
		assertEquals(1, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND type = 'ORDER_READY'",
				Integer.class, orderId));

		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(customer.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"CANCELLED"}
								"""))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("ILLEGAL_TRANSITION"));

		jdbcTemplate.update("UPDATE orders SET rider_id = ? WHERE id = ?", rider.id(), orderId);
		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(rider.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"PICKED_UP"}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("PICKED_UP"));
		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(rider.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"DELIVERED"}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("DELIVERED"));
		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(rider.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"DELIVERED"}
								"""))
				.andExpect(status().isOk());

		for (String token : List.of(customer.token(), restaurant.token(), rider.token(), adminToken)) {
			mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", bearer(token)))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.id").value(orderId.toString()))
					.andExpect(jsonPath("$.payment_status").value("PAID"))
					.andExpect(jsonPath("$.items[0].unit_price").value(12.30));
		}
		mockMvc.perform(get("/api/orders/" + orderId).header("Authorization", bearer(outsider.token())))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.details").isMap());

		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(restaurant.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"CANCELLED"}
								"""))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("ILLEGAL_TRANSITION"));

		assertEquals(4, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM order_status_history WHERE order_id = ?", Integer.class, orderId));
	}

	@Test
	void checksAuthorizationAndIllegalTransitionsForEveryRoleAtPlacedState() throws Exception {
		Actor customer = register("CUSTOMER");
		Actor restaurant = register("RESTAURANT");
		Actor rider = register("RIDER");
		Actor outsider = register("CUSTOMER");
		String adminToken = createAdminToken();
		List<Caller> callers = List.of(
				new Caller("CUSTOMER", customer.token()),
				new Caller("RESTAURANT", restaurant.token()),
				new Caller("RIDER", rider.token()),
				new Caller("ADMIN", adminToken));

		for (String target : List.of("ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED")) {
			for (Caller caller : callers) {
				UUID orderId = createOrder(customer, restaurant, UUID.randomUUID().toString(), "5.00");
				jdbcTemplate.update("UPDATE orders SET rider_id = ? WHERE id = ?", rider.id(), orderId);
				var request = post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(caller.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"" + target + "\"}");
				MvcResult result = mockMvc.perform(request).andReturn();

				if (target.equals("CANCELLED") && !caller.role().equals("RIDER")) {
					assertEquals(200, result.getResponse().getStatus(), target + " by " + caller.role());
				} else if (target.equals("ACCEPTED")
						&& (caller.role().equals("RESTAURANT") || caller.role().equals("ADMIN"))) {
					assertEquals(409, result.getResponse().getStatus(), target + " by " + caller.role());
					assertEquals("PAYMENT_REQUIRED",
							objectMapper.readTree(result.getResponse().getContentAsString())
									.get("error").get("code").asText());
				} else if ((target.equals("READY")
						&& (caller.role().equals("RESTAURANT") || caller.role().equals("ADMIN")))
						|| ((target.equals("PICKED_UP") || target.equals("DELIVERED"))
								&& (caller.role().equals("RIDER") || caller.role().equals("ADMIN")))) {
					assertEquals(409, result.getResponse().getStatus(), target + " by " + caller.role());
					assertEquals("ILLEGAL_TRANSITION",
							objectMapper.readTree(result.getResponse().getContentAsString())
									.get("error").get("code").asText());
				} else {
					assertEquals(403, result.getResponse().getStatus(), target + " by " + caller.role());
				}
			}
		}

		UUID customerCancel = createOrder(customer, restaurant, UUID.randomUUID().toString(), "5.00");
		mockMvc.perform(post("/api/orders/" + customerCancel + "/status")
						.header("Authorization", bearer(customer.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"CANCELLED"}
								"""))
				.andExpect(status().isOk());
		assertEquals(1, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND type = 'ORDER_CANCELLED'",
				Integer.class, customerCancel));
		assertNotEquals(customer.id(), outsider.id());
	}

	@Test
	void checksEveryTransitionFromEveryOrderStateForEachRole() throws Exception {
		Actor customer = register("CUSTOMER");
		Actor restaurant = register("RESTAURANT");
		Actor rider = register("RIDER");
		String adminToken = createAdminToken();
		List<Caller> callers = List.of(
				new Caller("CUSTOMER", customer.token()),
				new Caller("RESTAURANT", restaurant.token()),
				new Caller("RIDER", rider.token()),
				new Caller("ADMIN", adminToken));
		List<String> currentStates = List.of("PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED");
		List<String> targets = List.of("ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED");

		for (String current : currentStates) {
			for (String target : targets) {
				for (Caller caller : callers) {
					UUID orderId = createOrder(customer, restaurant, UUID.randomUUID().toString(), "5.00");
					jdbcTemplate.update(
							"UPDATE orders SET status = ?, payment_status = 'PAID', rider_id = ? WHERE id = ?",
							current, rider.id(), orderId);
					MvcResult result = mockMvc.perform(post("/api/orders/" + orderId + "/status")
									.header("Authorization", bearer(caller.token()))
									.contentType(MediaType.APPLICATION_JSON)
									.content("{\"status\":\"" + target + "\"}"))
							.andReturn();

					boolean authorized = switch (target) {
						case "ACCEPTED", "READY" ->
								caller.role().equals("RESTAURANT") || caller.role().equals("ADMIN");
						case "PICKED_UP", "DELIVERED" ->
								caller.role().equals("RIDER") || caller.role().equals("ADMIN");
						case "CANCELLED" -> !caller.role().equals("RIDER");
						default -> false;
					};
					if (!authorized) {
						assertEquals(403, result.getResponse().getStatus(),
								current + " to " + target + " by " + caller.role());
						continue;
					}

					boolean customerCancellation = target.equals("CANCELLED")
							&& caller.role().equals("CUSTOMER");
					boolean legal = current.equals(target)
							|| (current.equals("PLACED") && target.equals("ACCEPTED"))
							|| (current.equals("ACCEPTED") && target.equals("READY"))
							|| (current.equals("READY") && target.equals("PICKED_UP"))
							|| (current.equals("PICKED_UP") && target.equals("DELIVERED"))
							|| (target.equals("CANCELLED")
									&& (current.equals("PLACED") || current.equals("ACCEPTED")
											|| (!customerCancellation && current.equals("READY"))))
							&& (!customerCancellation || current.equals("PLACED") || current.equals("ACCEPTED"));
					assertEquals(legal ? 200 : 409, result.getResponse().getStatus(),
							current + " to " + target + " by " + caller.role());
					if (!legal) {
						assertEquals("ILLEGAL_TRANSITION",
								objectMapper.readTree(result.getResponse().getContentAsString())
										.get("error").get("code").asText());
					}
				}
			}
		}
	}

	@Test
	void validatesSignedPaymentsAndProcessesConcurrentDuplicateEventsOnce() throws Exception {
		Actor customer = register("CUSTOMER");
		Actor restaurant = register("RESTAURANT");
		UUID orderId = createOrder(customer, restaurant, UUID.randomUUID().toString(), "7.50");

		String validBody = webhookBody("event-parallel-" + UUID.randomUUID(), orderId, "7.50");
		long now = Instant.now().getEpochSecond();
		String validSignature = signature(now, validBody.getBytes(StandardCharsets.UTF_8));
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", "t=" + now + ",v1=" + "0".repeat(64))
						.contentType(MediaType.APPLICATION_JSON)
						.content(validBody))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error.code").value("INVALID_SIGNATURE"));
		long stale = now - 301;
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", signature(stale, validBody.getBytes(StandardCharsets.UTF_8)))
						.contentType(MediaType.APPLICATION_JSON)
						.content(validBody))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("STALE_SIGNATURE"));
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", "not-a-signature")
						.contentType(MediaType.APPLICATION_JSON)
						.content(validBody))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("MALFORMED_SIGNATURE"));

		ExecutorService executor = Executors.newFixedThreadPool(10);
		CountDownLatch ready = new CountDownLatch(10);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<CompletableFuture<Integer>> responses = new ArrayList<>();
			for (int index = 0; index < 10; index++) {
				responses.add(CompletableFuture.supplyAsync(() -> {
					ready.countDown();
					try {
						if (!start.await(10, TimeUnit.SECONDS)) {
							throw new IllegalStateException("Concurrent test did not start");
						}
						return mockMvc.perform(post("/api/payments/webhook")
										.header("X-Signature", validSignature)
										.contentType(MediaType.APPLICATION_JSON)
										.content(validBody))
								.andReturn().getResponse().getStatus();
					} catch (Exception exception) {
						throw new IllegalStateException(exception);
					}
				}, executor));
			}
			assertTrue(ready.await(10, TimeUnit.SECONDS));
			start.countDown();
			List<Integer> statuses = responses.stream().map(CompletableFuture::join).toList();
			assertEquals(10, statuses.stream().filter(code -> code == 200).count());
		} finally {
			executor.shutdownNow();
		}
		assertEquals(1, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM payment_events WHERE order_id = ?", Integer.class, orderId));
		assertEquals(1, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM order_status_history WHERE order_id = ?", Integer.class, orderId));
		assertEquals("PAID", jdbcTemplate.queryForObject(
				"SELECT payment_status FROM orders WHERE id = ?", String.class, orderId));
		assertEquals("ACCEPTED", jdbcTemplate.queryForObject(
				"SELECT status FROM orders WHERE id = ?", String.class, orderId));

		String wrongAmount = webhookBody("event-wrong-" + UUID.randomUUID(), orderId, "7.51");
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", signature(Instant.now().getEpochSecond(),
								wrongAmount.getBytes(StandardCharsets.UTF_8)))
						.contentType(MediaType.APPLICATION_JSON)
						.content(wrongAmount))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.error.code").value("PAYMENT_AMOUNT_MISMATCH"));
		assertEquals(0, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM payment_events WHERE event_id LIKE 'event-wrong-%'", Integer.class));

		String unknownOrderBody = webhookBody("event-unknown-" + UUID.randomUUID(), UUID.randomUUID(), "7.50");
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", signature(Instant.now().getEpochSecond(),
								unknownOrderBody.getBytes(StandardCharsets.UTF_8)))
						.contentType(MediaType.APPLICATION_JSON)
						.content(unknownOrderBody))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("ORDER_NOT_FOUND"));

		String ignoredBody = """
				{"id":"ignored-%s","type":"payment.refunded"}
				""".formatted(UUID.randomUUID());
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", signature(Instant.now().getEpochSecond(),
								ignoredBody.getBytes(StandardCharsets.UTF_8)))
						.contentType(MediaType.APPLICATION_JSON)
						.content(ignoredBody))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ignored"));
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", validSignature)
						.contentType(MediaType.APPLICATION_JSON)
						.content(validBody))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("duplicate"));

		UUID cancelledOrder = createOrder(customer, restaurant, UUID.randomUUID().toString(), "7.50");
		mockMvc.perform(post("/api/orders/" + cancelledOrder + "/status")
						.header("Authorization", bearer(customer.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"CANCELLED"}
								"""))
				.andExpect(status().isOk());
		String cancelledPayment = webhookBody(
				"event-cancelled-" + UUID.randomUUID(), cancelledOrder, "7.50");
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", signature(Instant.now().getEpochSecond(),
								cancelledPayment.getBytes(StandardCharsets.UTF_8)))
						.contentType(MediaType.APPLICATION_JSON)
						.content(cancelledPayment))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("processed"));
		assertEquals("CANCELLED", jdbcTemplate.queryForObject(
				"SELECT status FROM orders WHERE id = ?", String.class, cancelledOrder));
		assertEquals("UNPAID", jdbcTemplate.queryForObject(
				"SELECT payment_status FROM orders WHERE id = ?", String.class, cancelledOrder));
		assertEquals(1, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM payment_events WHERE order_id = ?", Integer.class, cancelledOrder));
	}

	private void assertWebhook(UUID orderId, String eventId, String amount, String response, int statusCode)
			throws Exception {
		String body = webhookBody(eventId, orderId, amount);
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", signature(Instant.now().getEpochSecond(),
								body.getBytes(StandardCharsets.UTF_8)))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().is(statusCode))
				.andExpect(jsonPath("$.status").value(response));
	}

	private UUID createOrder(Actor customer, Actor restaurant, String key, String amount) throws Exception {
		MvcResult result = mockMvc.perform(post("/api/orders")
						.header("Authorization", bearer(customer.token()))
						.header("Idempotency-Key", key)
						.contentType(MediaType.APPLICATION_JSON)
						.content(orderBody(restaurant.id(), amount)))
				.andExpect(status().isCreated())
				.andReturn();
		return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
	}

	private Actor register(String role) throws Exception {
		String email = role.toLowerCase() + "-" + UUID.randomUUID() + "@phase-two.test";
		String body = objectMapper.writeValueAsString(java.util.Map.of(
				"email", email, "password", "Phase-Two-Password-123", "role", role));
		MvcResult result = mockMvc.perform(post("/api/auth/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isCreated())
				.andReturn();
		JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
		return new Actor(UUID.fromString(json.get("id").asText()), json.get("token").asText());
	}

	private String createAdminToken() {
		UUID adminId = UUID.randomUUID();
		jdbcTemplate.update("""
				INSERT INTO users (id, email, password_hash, role)
				VALUES (?, ?, 'not-used-in-this-test', 'admin')
				""", adminId, "admin-" + adminId + "@phase-two.test");
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
				.issuer("tomato-live")
				.subject(adminId.toString())
				.issuedAt(now)
				.expiresAt(now.plusSeconds(3600))
				.claim("roles", List.of("ADMIN"))
				.build();
		return jwtEncoder.encode(JwtEncoderParameters.from(
				JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
	}

	private String orderBody(UUID restaurantId, String amount) {
		return """
				{"restaurant_id":"%s","items":[{"name":"Tomato soup","quantity":1,"unit_price":%s}],
				 "delivery_lat":37.7,"delivery_lng":-122.4,"ignored_field":"ignored"}
				""".formatted(restaurantId, amount);
	}

	private String webhookBody(String eventId, UUID orderId, String amount) {
		return """
				{"id":"%s","type":"payment.succeeded","data":{"order_id":"%s","amount":%s}}
				""".formatted(eventId, orderId, amount);
	}

	private String signature(long timestamp, byte[] rawBody) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			mac.update(Long.toString(timestamp).getBytes(StandardCharsets.US_ASCII));
			mac.update((byte) '.');
			mac.update(rawBody);
			return "t=" + timestamp + ",v1=" + java.util.HexFormat.of().formatHex(mac.doFinal());
		} catch (Exception exception) {
			throw new IllegalStateException(exception);
		}
	}

	private String bearer(String token) {
		return "Bearer " + token;
	}

	private record Actor(UUID id, String token) {
	}

	private record Caller(String role, String token) {
	}
}
