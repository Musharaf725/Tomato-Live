package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.tomatolive.dispatch.service.DispatchService;
import com.tomatolive.tracking.service.TrackingSubscriptionRegistry;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TrackingIntegrationTests {

	private static final String WEBHOOK_SECRET = "phase-four-test-webhook-secret";
	private static final double BASE_LAT = 37.7749;
	private static final double BASE_LNG = -122.4194;
	private static final HttpClient HTTP = HttpClient.newHttpClient();

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("app.eval.enabled", () -> true);
		registry.add("app.payments.webhook-secret", () -> WEBHOOK_SECRET);
		registry.add("app.dispatch.schedulers-enabled", () -> false);
		registry.add("app.tracking.average-speed-kmh", () -> 20);
		registry.add("app.tracking.prep-buffer-seconds", () -> 60);
		registry.add("app.tracking.heartbeat-interval-ms", () -> 100);
	}

	@LocalServerPort
	private int port;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private DispatchService dispatchService;

	@Autowired
	private TrackingSubscriptionRegistry registry;

	@Test
	void trackEndpointUsesUniform401403And404Responses() throws Exception {
		Actors actors = createActors();
		UUID orderId = createPlacedOrder(actors, BASE_LAT, BASE_LNG);

		HttpResponse<String> unauthenticated = get("/api/orders/" + orderId + "/track", null);
		assertEquals(401, unauthenticated.statusCode());
		assertErrorEnvelope(unauthenticated.body(), "unauthorized");

		HttpResponse<String> unknown = get(
				"/api/orders/" + UUID.randomUUID() + "/track?access_token=" + actors.customerToken(), null);
		assertEquals(404, unknown.statusCode());
		assertErrorEnvelope(unknown.body(), "ORDER_NOT_FOUND");

		HttpResponse<String> forbidden = get(
				"/api/orders/" + orderId + "/track?access_token=" + actors.otherCustomerToken(), null);
		assertEquals(403, forbidden.statusCode());
		assertErrorEnvelope(forbidden.body(), "forbidden");

		try (SseClient headerAuthenticated = SseClient.open(
				uri("/api/orders/" + orderId + "/track"), actors.customerToken())) {
			assertEquals("snapshot", headerAuthenticated.nextEvent().event());
		}
		Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
				assertEquals(0, registry.subscriberCount(orderId)));
	}

	@Test
	void snapshotArrivesFirstAndStatusesArriveInOrderBeforeStreamCloses() throws Exception {
		ReadyOrder ready = createReadyAssignedOrder(BASE_LAT + 0.001, BASE_LNG, BASE_LAT, BASE_LNG);
		try (SseClient stream = subscribe(ready.orderId(), ready.actors().customerToken())) {
			Event snapshot = stream.nextEvent();
			assertEquals("snapshot", snapshot.event());
			assertEquals(ready.orderId().toString(), json(snapshot).get("order_id").asText());
			assertEquals("READY", json(snapshot).get("status").asText());
			assertEquals(ready.riderId().toString(), json(snapshot).get("rider").get("id").asText());

			assertEquals(200, post("/api/orders/" + ready.orderId() + "/status",
					ready.riderToken(), "{\"status\":\"PICKED_UP\"}").statusCode());
			assertEquals(200, post("/api/orders/" + ready.orderId() + "/status",
					ready.riderToken(), "{\"status\":\"DELIVERED\"}").statusCode());

			Event pickedUp = stream.nextEventNamed("status");
			Event delivered = stream.nextEventNamed("status");
			assertEquals("PICKED_UP", json(pickedUp).get("status").asText());
			assertEquals("DELIVERED", json(delivered).get("status").asText());
			assertTrue(Long.parseLong(delivered.id()) > Long.parseLong(pickedUp.id()));
			assertTrue(stream.awaitClosed(Duration.ofSeconds(5)));
			assertEquals(0, registry.subscriberCount(ready.orderId()));
		}
	}

	@Test
	void locationEventsContainEtaAndEtaDecreasesAsRiderMovesCloser() throws Exception {
		ReadyOrder ready = createReadyAssignedOrder(BASE_LAT + 0.004, BASE_LNG, BASE_LAT, BASE_LNG);
		try (SseClient stream = subscribe(ready.orderId(), ready.actors().customerToken())) {
			Event snapshot = stream.nextEvent();
			assertEquals("snapshot", snapshot.event());
			int originalEta = json(snapshot).get("eta_seconds").asInt();

			assertEquals(200, get("/api/orders/" + ready.orderId(), ready.actors().customerToken()).statusCode());
			assertTrue(get("/api/orders/" + ready.orderId(), ready.actors().customerToken())
					.body().contains("\"eta_seconds\":"));

			assertEquals(200, post("/api/riders/" + ready.riderId() + "/location",
					ready.riderToken(), "{\"lat\":" + BASE_LAT + ",\"lng\":" + BASE_LNG + "}").statusCode());
			Event location = stream.nextEventNamed("location");
			JsonNode locationData = json(location);
			assertEquals(ready.riderId().toString(), locationData.get("rider_id").asText());
			assertEquals(BASE_LAT, locationData.get("lat").asDouble(), 0.000001);
			int updatedEta = locationData.get("eta_seconds").asInt();
			assertTrue(updatedEta < originalEta);
			Event eta = stream.nextEventNamed("eta");
			assertEquals(updatedEta, json(eta).get("eta_seconds").asInt());
			assertTrue(Long.parseLong(location.id()) > Long.parseLong(snapshot.id()));
			assertTrue(Long.parseLong(eta.id()) > Long.parseLong(location.id()));
		}
	}

	@Test
	void closingClientConnectionRemovesItsSubscription() throws Exception {
		ReadyOrder ready = createReadyAssignedOrder(BASE_LAT + 0.001, BASE_LNG, BASE_LAT, BASE_LNG);
		SseClient stream = subscribe(ready.orderId(), ready.actors().customerToken());
		assertEquals("snapshot", stream.nextEvent().event());
		assertEquals(1, registry.subscriberCount(ready.orderId()));
		stream.close();

		assertEquals(200, post("/api/orders/" + ready.orderId() + "/status",
				ready.riderToken(), "{\"status\":\"PICKED_UP\"}").statusCode());
		Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
				assertEquals(0, registry.subscriberCount(ready.orderId())));
	}

	private ReadyOrder createReadyAssignedOrder(
			double initialRiderLat, double initialRiderLng, double deliveryLat, double deliveryLng) throws Exception {
		jdbcTemplate.update("UPDATE rider_locations SET online = FALSE WHERE online = TRUE");
		Actors actors = createActors();
		Rider rider = actors.riders().get(0);
		assertEquals(200, post("/api/riders/" + rider.id() + "/location", rider.token(),
				"{\"lat\":" + initialRiderLat + ",\"lng\":" + initialRiderLng + "}").statusCode());
		UUID orderId = createPlacedOrder(actors, deliveryLat, deliveryLng);
		payOrder(orderId);
		assertEquals(200, post("/api/orders/" + orderId + "/status",
				actors.restaurantToken(), "{\"status\":\"READY\"}").statusCode());
		assertTrue(dispatchService.dispatch(orderId));
		UUID offerId = jdbcTemplate.queryForObject(
				"SELECT id FROM dispatch_offers WHERE order_id = ? AND rider_id = ?",
				UUID.class, orderId, rider.id());
		assertEquals(200, post("/api/riders/" + rider.id() + "/offers/" + offerId + "/accept",
				rider.token(), "{}").statusCode());
		return new ReadyOrder(actors, orderId, rider.id(), rider.token());
	}

	private Actors createActors() throws Exception {
		String request = """
				{"riders":1,"restaurants":1,"customers":2,
				 "near":{"lat":37.7749,"lng":-122.4194},"rider_capacity":2}
				""";
		HttpResponse<String> response = post("/api/eval/actors", null, request);
		assertEquals(200, response.statusCode(), response.body());
		JsonNode json = objectMapper.readTree(response.body());
		JsonNode riderNode = json.get("riders").get(0);
		JsonNode restaurantNode = json.get("restaurants").get(0);
		return new Actors(
				List.of(new Rider(UUID.fromString(riderNode.get("id").asText()), riderNode.get("token").asText())),
				UUID.fromString(restaurantNode.get("id").asText()),
				restaurantNode.get("token").asText(),
				json.get("customers").get(0).get("token").asText(),
				json.get("customers").get(1).get("token").asText());
	}

	private UUID createPlacedOrder(Actors actors, double deliveryLat, double deliveryLng) throws Exception {
		String body = """
				{"restaurant_id":"%s","items":[{"name":"Meal","quantity":1,"unit_price":10.00}],
				 "delivery_lat":%.7f,"delivery_lng":%.7f}
				""".formatted(actors.restaurantId(), deliveryLat, deliveryLng);
		HttpResponse<String> response = post("/api/orders", actors.customerToken(), body,
				"Idempotency-Key", UUID.randomUUID().toString());
		assertEquals(201, response.statusCode(), response.body());
		return UUID.fromString(objectMapper.readTree(response.body()).get("id").asText());
	}

	private void payOrder(UUID orderId) throws Exception {
		String body = """
				{"id":"phase-four-%s","type":"payment.succeeded",
				 "data":{"order_id":"%s","amount":10.00}}
				""".formatted(UUID.randomUUID(), orderId);
		HttpResponse<String> response = post("/api/payments/webhook", null, body,
				"X-Signature", signature(body));
		assertEquals(200, response.statusCode(), response.body());
	}

	private String signature(String body) throws Exception {
		long timestamp = Instant.now().getEpochSecond();
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		mac.update(Long.toString(timestamp).getBytes(StandardCharsets.US_ASCII));
		mac.update((byte) '.');
		mac.update(body.getBytes(StandardCharsets.UTF_8));
		return "t=" + timestamp + ",v1=" + java.util.HexFormat.of().formatHex(mac.doFinal());
	}

	private HttpResponse<String> get(String path, String token) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).GET();
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> post(String path, String token, String body) throws Exception {
		return post(path, token, body, null, null);
	}

	private HttpResponse<String> post(
			String path, String token, String body, String header, String value) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body));
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		if (header != null) {
			builder.header(header, value);
		}
		return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private SseClient subscribe(UUID orderId, String token) throws Exception {
		return SseClient.open(uri("/api/orders/" + orderId + "/track?access_token=" + token), null);
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

	private JsonNode json(Event event) throws Exception {
		return objectMapper.readTree(event.data());
	}

	private void assertErrorEnvelope(String body, String code) throws Exception {
		JsonNode error = objectMapper.readTree(body).get("error");
		assertNotNull(error);
		assertEquals(code, error.get("code").asText());
		assertTrue(error.has("message"));
		assertTrue(error.has("details"));
	}

	private record Rider(UUID id, String token) {
	}

	private record Actors(
			List<Rider> riders,
			UUID restaurantId,
			String restaurantToken,
			String customerToken,
			String otherCustomerToken) {
	}

	private record ReadyOrder(Actors actors, UUID orderId, UUID riderId, String riderToken) {
	}

	private record Event(String id, String event, String data) {
	}

	private static final class SseClient implements AutoCloseable {
		private final InputStream body;
		private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
		private final CountDownLatch closed = new CountDownLatch(1);
		private final AtomicReference<IOException> readerFailure = new AtomicReference<>();

		private SseClient(InputStream body) {
			this.body = body;
			Thread reader = new Thread(this::readEvents, "tracking-test-sse-reader");
			reader.setDaemon(true);
			reader.start();
		}

		private static SseClient open(URI uri, String token) throws Exception {
			HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
					.header("Accept", "text/event-stream")
					.timeout(Duration.ofSeconds(10));
			if (token != null) {
				builder.header("Authorization", "Bearer " + token);
			}
			HttpRequest request = builder.GET().build();
			HttpResponse<InputStream> response = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
					.get(10, TimeUnit.SECONDS);
			if (response.statusCode() != 200) {
				try (InputStream input = response.body()) {
					String body = new String(input.readAllBytes(), StandardCharsets.UTF_8);
					throw new AssertionError("Expected 200 SSE response, got " + response.statusCode() + ": " + body);
				}
			}
			return new SseClient(response.body());
		}

		private Event nextEvent() throws InterruptedException {
			Event event = events.poll(10, TimeUnit.SECONDS);
			if (event == null) {
				IOException failure = readerFailure.get();
				throw new AssertionError("Timed out waiting for SSE event", failure);
			}
			if ("__closed__".equals(event.event())) {
				throw new AssertionError("SSE stream closed before the expected event");
			}
			return event;
		}

		private Event nextEventNamed(String name) throws InterruptedException {
			Event event;
			do {
				event = nextEvent();
			} while (!name.equals(event.event()));
			return event;
		}

		private boolean awaitClosed(Duration timeout) throws InterruptedException {
			return closed.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}

		private void readEvents() {
			String id = "";
			String eventName = "message";
			StringBuilder data = new StringBuilder();
			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(body, StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					if (line.isEmpty()) {
						if (!data.isEmpty()) {
							events.offer(new Event(id, eventName, data.toString()));
						}
						id = "";
						eventName = "message";
						data.setLength(0);
					} else if (line.startsWith(":")) {
						continue;
					} else if (line.startsWith("id:")) {
						id = line.substring(3).stripLeading();
					} else if (line.startsWith("event:")) {
						eventName = line.substring(6).stripLeading();
					} else if (line.startsWith("data:")) {
						if (!data.isEmpty()) {
							data.append('\n');
						}
						data.append(line.substring(5).stripLeading());
					}
				}
			} catch (IOException exception) {
				readerFailure.set(exception);
			} finally {
				closed.countDown();
				events.offer(new Event("", "__closed__", ""));
			}
		}

		@Override
		public void close() throws IOException {
			body.close();
		}
	}
}
