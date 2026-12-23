package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.tomatolive.dispatch.repo.DispatchRepository;
import com.tomatolive.dispatch.service.DispatchLifecycleService;
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PhaseThreeIntegrationTests {

	private static final double BASE_LAT = 37.7749;
	private static final double BASE_LNG = -122.4194;
	private static final String WEBHOOK_SECRET = "phase-three-test-webhook-secret";

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("app.dispatch.schedulers-enabled", () -> true);
		registry.add("app.dispatch.poll-ms", () -> 100);
		registry.add("app.dispatch.offer-ttl-seconds", () -> 10);
		registry.add("app.dispatch.location-offline-seconds", () -> 60);
		registry.add("app.dispatch.radius-km", () -> 5);
		registry.add("app.dispatch.reoffer-cooldown-seconds", () -> 1);
		registry.add("app.eval.enabled", () -> true);
		registry.add("app.payments.webhook-secret", () -> WEBHOOK_SECRET);
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JwtEncoder jwtEncoder;

	@Autowired
	private com.tomatolive.dispatch.service.DispatchService dispatchService;

	@Autowired
	private DispatchRepository dispatchRepository;

	@Autowired
	private DispatchLifecycleService dispatchLifecycleService;

	@BeforeAll
	void resetPreviousDispatchTestWork() {
		cleanupTestDispatchState();
	}

	@AfterEach
	void cleanupDispatchTestWork() {
		cleanupTestDispatchState();
	}

	@Test
	void offersNearestAvailableRiderAndSkipsFullOfflineAndOutOfRadiusRiders() throws Exception {
		Actors actors = createActors(5, 1);
		Rider nearest = actors.riders().get(0);
		Rider nextNearest = actors.riders().get(1);
		Rider full = actors.riders().get(2);
		Rider offline = actors.riders().get(3);
		Rider outside = actors.riders().get(4);
		updateLocation(nearest, BASE_LAT + 0.0001, BASE_LNG);
		updateLocation(nextNearest, BASE_LAT + 0.001, BASE_LNG);
		updateLocation(full, BASE_LAT + 0.0002, BASE_LNG);
		updateLocation(offline, BASE_LAT + 0.0003, BASE_LNG);
		updateLocation(outside, BASE_LAT + 0.1, BASE_LNG);
		jdbcTemplate.update("UPDATE riders SET active_count = capacity WHERE id = ?", full.id());
		jdbcTemplate.update("UPDATE rider_locations SET online = FALSE WHERE rider_id = ?", offline.id());

		UUID orderId = createReadyOrder(actors);
		awaitOffer(nearest.id(), orderId, "PENDING");
		assertEquals(0, offerCount(nextNearest.id(), orderId));
		assertEquals(0, offerCount(full.id(), orderId));
		assertEquals(0, offerCount(offline.id(), orderId));
		assertEquals(0, offerCount(outside.id(), orderId));

		mockMvc.perform(get("/api/riders/" + nearest.id() + "/offers")
						.header("Authorization", bearer(nearest.token())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.offers.length()").value(1))
				.andExpect(jsonPath("$.offers[0].offer_id").exists())
				.andExpect(jsonPath("$.offers[0].order_id").value(orderId.toString()))
				.andExpect(jsonPath("$.offers[0].expires_at").doesNotExist());
	}

	@Test
	void searchesPastTenNearestRidersAtCapacity() throws Exception {
		Actors actors = createActors(11, 1);
		for (int index = 0; index < 10; index++) {
			Rider full = actors.riders().get(index);
			updateLocation(full, BASE_LAT + (index + 1) * 0.00001, BASE_LNG);
			jdbcTemplate.update("UPDATE riders SET active_count = capacity WHERE id = ?", full.id());
		}
		Rider available = actors.riders().get(10);
		updateLocation(available, BASE_LAT + 0.001, BASE_LNG);

		UUID orderId = createReadyOrder(actors);
		awaitOffer(available.id(), orderId, "PENDING");
		assertEquals(0, actors.riders().subList(0, 10).stream()
				.mapToInt(rider -> offerCount(rider.id(), orderId)).sum());
	}

	@Test
	void reoffersExpiredRiderOnlyAfterCooldown() throws Exception {
		Actors actors = createActors(1, 1);
		Rider rider = actors.riders().get(0);
		UUID orderId = createReadyOrder(actors);
		awaitOffer(rider.id(), orderId, "PENDING");
		UUID firstOffer = offerId(rider.id(), orderId);
		expireOfferNow(firstOffer);
		dispatchLifecycleService.expirePendingOffers(10);
		assertEquals("EXPIRED", offerStatus(firstOffer));

		assertEquals(0, liveOfferCount(orderId));
		assertFalse(dispatchService.dispatch(orderId), "an expired rider must remain in cooldown");
		assertEquals(1, offerCount(rider.id(), orderId));

		Awaitility.await().atMost(Duration.ofSeconds(5)).until(() ->
				offerCount(rider.id(), orderId) == 2 || dispatchService.dispatch(orderId));
		assertEquals(2, offerCount(rider.id(), orderId),
				"the rider should be offered the order after cooldown");
		assertEquals(1, liveOfferCount(orderId));
	}

	@Test
	void orderIsAssignedAfterEveryRiderOfferExpires() throws Exception {
		Actors actors = createActors(2, 1);
		Rider first = actors.riders().get(0);
		Rider second = actors.riders().get(1);
		updateLocation(first, BASE_LAT + 0.0001, BASE_LNG);
		updateLocation(second, BASE_LAT + 0.001, BASE_LNG);
		UUID orderId = createReadyOrder(actors);

		awaitOffer(first.id(), orderId, "PENDING");
		UUID firstOffer = offerId(first.id(), orderId);
		expireOfferNow(firstOffer);
		dispatchLifecycleService.expirePendingOffers(10);
		jdbcTemplate.update("UPDATE rider_locations SET online = FALSE WHERE rider_id = ?", first.id());
		awaitOffer(second.id(), orderId, "PENDING");

		UUID secondOffer = pendingOfferId(second.id(), orderId);
		expireOfferNow(secondOffer);
		dispatchLifecycleService.expirePendingOffers(10);
		jdbcTemplate.update("""
				UPDATE rider_locations SET online = FALSE
				WHERE rider_id IN (?, ?)
				""", first.id(), second.id());
		assertEquals("EXPIRED", offerStatus(firstOffer));
		assertEquals("EXPIRED", offerStatus(secondOffer));
		assertEquals(2, jdbcTemplate.queryForObject("""
				SELECT count(DISTINCT rider_id) FROM dispatch_offers
				WHERE order_id = ? AND status = 'EXPIRED'
				""", Integer.class, orderId));
		assertEquals(0, liveOfferCount(orderId));
		assertEquals(0, riderActiveCount(first.id()));
		assertEquals(0, riderActiveCount(second.id()));

		Thread.sleep(1100);
		jdbcTemplate.update("UPDATE rider_locations SET online = TRUE WHERE rider_id = ?", first.id());
		dispatchService.dispatch(orderId);
		awaitOffer(first.id(), orderId, "PENDING");
		UUID pendingRider = first.id();
		Rider assignedRider = actors.riders().stream()
				.filter(rider -> rider.id().equals(pendingRider))
				.findFirst().orElseThrow();
		UUID pendingOffer = pendingOfferId(pendingRider, orderId);
		mockMvc.perform(post("/api/riders/" + pendingRider + "/offers/" + pendingOffer + "/accept")
						.header("Authorization", bearer(assignedRider.token())))
				.andExpect(status().isOk());
		assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM dispatch_offers
				WHERE order_id = ? AND status = 'ACCEPTED'
				""", Integer.class, orderId));
		assertEquals(1, jdbcTemplate.queryForObject(
				"SELECT count(*) FROM orders WHERE id = ? AND rider_id IS NOT NULL",
				Integer.class, orderId));
	}

	@Test
	void locationUpsertAcceptsAliasesAndEnforcesRiderOrAdminOwnership() throws Exception {
		Actors actors = createActors(2, 2);
		Rider rider = actors.riders().get(0);
		Rider other = actors.riders().get(1);
		assertEquals(BASE_LAT, jdbcTemplate.queryForObject(
				"SELECT lat FROM rider_locations WHERE rider_id = ?", Double.class, rider.id()));
		assertTrue(jdbcTemplate.queryForObject(
				"SELECT online FROM rider_locations WHERE rider_id = ?", Boolean.class, rider.id()));
		mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
						.header("Authorization", bearer(rider.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"latitude":37.78,"longitude":-122.42}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ok"));
		assertEquals(37.78, jdbcTemplate.queryForObject(
				"SELECT lat FROM rider_locations WHERE rider_id = ?", Double.class, rider.id()));
		assertTrue(jdbcTemplate.queryForObject(
				"SELECT online FROM rider_locations WHERE rider_id = ?", Boolean.class, rider.id()));

		mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
						.header("Authorization", bearer(other.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"lat":37.79,"lng":-122.42}
								"""))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("forbidden"));

		mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
						.header("Authorization", bearer(actors.customerToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"lat":91,"lng":-122.42}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("validation_error"));

		String adminToken = createAdminToken();
		mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
						.header("Authorization", bearer(adminToken))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"lat":37.79,"lng":-122.42}
								"""))
				.andExpect(status().isOk());
	}

	@Test
	void expiresOfferAndReassignsOrderWhileRejectingLateAccepts() throws Exception {
		Actors actors = createActors(2, 1);
		Rider nearest = actors.riders().get(0);
		Rider next = actors.riders().get(1);
		updateLocation(nearest, BASE_LAT + 0.0001, BASE_LNG);
		updateLocation(next, BASE_LAT + 0.001, BASE_LNG);
		UUID orderId = createReadyOrder(actors);
		awaitOffer(nearest.id(), orderId, "PENDING");
		UUID firstOffer = offerId(nearest.id(), orderId);

		jdbcTemplate.update("UPDATE dispatch_offers SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?",
				firstOffer);
		mockMvc.perform(post("/api/riders/" + nearest.id() + "/offers/" + firstOffer + "/accept")
						.header("Authorization", bearer(nearest.token())))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("OFFER_EXPIRED"));

		dispatchLifecycleService.expirePendingOffers(10);
		dispatchService.dispatch(orderId);
		awaitOffer(next.id(), orderId, "PENDING");
		mockMvc.perform(post("/api/riders/" + nearest.id() + "/offers/" + firstOffer + "/accept")
						.header("Authorization", bearer(nearest.token())))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("OFFER_EXPIRED"));

		UUID nextOffer = offerId(next.id(), orderId);
		mockMvc.perform(post("/api/riders/" + next.id() + "/offers/" + nextOffer + "/accept")
						.header("Authorization", bearer(next.token())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("accepted"));
		assertEquals(next.id(), jdbcTemplate.queryForObject(
				"SELECT rider_id FROM orders WHERE id = ?", UUID.class, orderId));
		assertEquals("ACCEPTED", offerStatus(nextOffer));
	}

	@Test
	void rejectingOfferReleasesCapacityAndOffersToNextRider() throws Exception {
		Actors actors = createActors(2, 1);
		Rider first = actors.riders().get(0);
		Rider second = actors.riders().get(1);
		updateLocation(first, BASE_LAT + 0.0001, BASE_LNG);
		updateLocation(second, BASE_LAT + 0.001, BASE_LNG);
		UUID orderId = createReadyOrder(actors);
		awaitOffer(first.id(), orderId, "PENDING");
		UUID firstOffer = offerId(first.id(), orderId);

		mockMvc.perform(post("/api/riders/" + first.id() + "/offers/" + firstOffer + "/reject")
						.header("Authorization", bearer(first.token())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("rejected"));

		assertEquals("REJECTED", offerStatus(firstOffer));
		assertEquals(0, riderActiveCount(first.id()));
		awaitOffer(second.id(), orderId, "PENDING");
		assertEquals(1, riderActiveCount(second.id()));
	}

	@Test
	void twentyParallelDispatchesCreateOneLiveOfferAndParallelAcceptsAssignOnce() throws Exception {
		Actors actors = createActors(1, 2);
		Rider rider = actors.riders().get(0);
		UUID orderId = createPlacedOrder(actors);
		jdbcTemplate.update("UPDATE orders SET status = 'READY' WHERE id = ?", orderId);

		ExecutorService dispatchPool = Executors.newFixedThreadPool(20);
		CountDownLatch dispatchReady = new CountDownLatch(20);
		CountDownLatch dispatchStart = new CountDownLatch(1);
		try {
			List<CompletableFuture<Boolean>> calls = new ArrayList<>();
			for (int index = 0; index < 20; index++) {
				calls.add(CompletableFuture.supplyAsync(() -> {
					dispatchReady.countDown();
					try {
						assertTrue(dispatchStart.await(10, TimeUnit.SECONDS));
						return dispatchService.dispatch(orderId);
					} catch (Exception exception) {
						throw new IllegalStateException(exception);
					}
				}, dispatchPool));
			}
			assertTrue(dispatchReady.await(10, TimeUnit.SECONDS));
			dispatchStart.countDown();
			calls.forEach(CompletableFuture::join);
		} finally {
			dispatchPool.shutdownNow();
		}
		assertEquals(1, liveOfferCount(orderId));
		assertEquals(1, riderActiveCount(rider.id()));

		UUID offerId = offerId(rider.id(), orderId);
		ExecutorService acceptPool = Executors.newFixedThreadPool(20);
		CountDownLatch acceptReady = new CountDownLatch(20);
		CountDownLatch acceptStart = new CountDownLatch(1);
		try {
			List<CompletableFuture<Integer>> calls = new ArrayList<>();
			for (int index = 0; index < 20; index++) {
				calls.add(CompletableFuture.supplyAsync(() -> {
					acceptReady.countDown();
					try {
						assertTrue(acceptStart.await(10, TimeUnit.SECONDS));
						return mockMvc.perform(post("/api/riders/" + rider.id() + "/offers/" + offerId + "/accept")
										.header("Authorization", bearer(rider.token())))
								.andReturn().getResponse().getStatus();
					} catch (Exception exception) {
						throw new IllegalStateException(exception);
					}
				}, acceptPool));
			}
			assertTrue(acceptReady.await(10, TimeUnit.SECONDS));
			acceptStart.countDown();
			List<Integer> statuses = calls.stream().map(CompletableFuture::join).toList();
			assertEquals(20, statuses.stream().filter(code -> code == 200).count());
		} finally {
			acceptPool.shutdownNow();
		}
		assertEquals(1, liveOfferCount(orderId));
		assertEquals(rider.id(), jdbcTemplate.queryForObject(
				"SELECT rider_id FROM orders WHERE id = ?", UUID.class, orderId));
		assertEquals(1, riderActiveCount(rider.id()));
	}

	@Test
	void fortyConcurrentOrdersNeverExceedCapacityOrDoubleAssign() throws Exception {
		Actors actors = createActors(10, 2);
		List<UUID> orders = new ArrayList<>();
		for (int index = 0; index < 40; index++) {
			UUID orderId = createPlacedOrder(actors);
			jdbcTemplate.update("UPDATE orders SET status = 'READY' WHERE id = ?", orderId);
			orders.add(orderId);
		}
		for (Rider rider : actors.riders()) {
			updateLocation(rider, BASE_LAT, BASE_LNG);
		}
		Integer freshLocationCount = jdbcTemplate.queryForObject("""
				SELECT count(*) FROM rider_locations
				WHERE rider_id IN (%s) AND online = TRUE
					AND updated_at > CURRENT_TIMESTAMP - INTERVAL '60 seconds'
				""".formatted(placeholders(actors.riders().size())), Integer.class,
				riderIds(actors.riders()));
		assertEquals(10, freshLocationCount, jdbcTemplate.queryForList("""
				SELECT rider_id, online, updated_at, CURRENT_TIMESTAMP - updated_at AS age
				FROM rider_locations WHERE rider_id IN (%s)
				""".formatted(placeholders(actors.riders().size())), riderIds(actors.riders())).toString());
		assertEquals(10, dispatchRepository.findNearbyUntriedRiders(
				orders.get(0), BASE_LAT, BASE_LNG, 5, 60, 1).size());

		ExecutorService executor = Executors.newFixedThreadPool(40);
		CountDownLatch ready = new CountDownLatch(40);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<CompletableFuture<Boolean>> calls = new ArrayList<>();
			for (UUID orderId : orders) {
				calls.add(CompletableFuture.supplyAsync(() -> {
					ready.countDown();
					try {
						assertTrue(start.await(10, TimeUnit.SECONDS));
						return dispatchService.dispatch(orderId);
					} catch (Exception exception) {
						throw new IllegalStateException(exception);
					}
				}, executor));
			}
			assertTrue(ready.await(10, TimeUnit.SECONDS));
			start.countDown();
			calls.forEach(CompletableFuture::join);
		} finally {
			executor.shutdownNow();
		}

		assertEquals(0, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM riders WHERE id IN (%s) AND active_count > capacity
				""".formatted(placeholders(actors.riders().size())), Integer.class,
				riderIds(actors.riders())));
		assertEquals(0, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM (
					SELECT order_id FROM dispatch_offers
					WHERE order_id IN (%s) AND status IN ('PENDING', 'ACCEPTED')
					GROUP BY order_id HAVING count(*) > 1
				) duplicate_offers
				""".formatted(placeholders(orders.size())), Integer.class, orders.toArray()));
		List<OfferAssignment> offered = jdbcTemplate.query("""
				SELECT id, rider_id FROM dispatch_offers
				WHERE order_id IN (%s) AND status = 'PENDING'
				""".formatted(placeholders(orders.size())), (rs, row) -> new OfferAssignment(
				rs.getObject("id", UUID.class),
				rs.getObject("rider_id", UUID.class)), orders.toArray());
		assertEquals(20, offered.size());
		ExecutorService acceptExecutor = Executors.newFixedThreadPool(offered.size());
		CountDownLatch acceptReady = new CountDownLatch(offered.size());
		CountDownLatch acceptStart = new CountDownLatch(1);
		try {
			List<CompletableFuture<Integer>> accepts = offered.stream()
					.map(offer -> CompletableFuture.supplyAsync(() -> {
						Rider rider = actors.riders().stream()
								.filter(candidate -> candidate.id().equals(offer.riderId()))
								.findFirst().orElseThrow();
						acceptReady.countDown();
						try {
							assertTrue(acceptStart.await(10, TimeUnit.SECONDS));
							return mockMvc.perform(post("/api/riders/" + rider.id()
											+ "/offers/" + offer.offerId() + "/accept")
											.header("Authorization", bearer(rider.token())))
									.andReturn().getResponse().getStatus();
						} catch (Exception exception) {
							throw new IllegalStateException(exception);
						}
					}, acceptExecutor))
					.toList();
			assertTrue(acceptReady.await(10, TimeUnit.SECONDS));
			acceptStart.countDown();
			assertEquals(offered.size(), accepts.stream()
					.map(CompletableFuture::join)
					.filter(statusCode -> statusCode == 200)
					.count());
		} finally {
			acceptExecutor.shutdownNow();
		}
		assertEquals(0, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM riders rider
				WHERE rider.id IN (%s)
					AND rider.active_count <> (
						SELECT count(*) FROM dispatch_offers offer
						WHERE offer.rider_id = rider.id AND offer.status IN ('PENDING', 'ACCEPTED')
					)
				""".formatted(placeholders(actors.riders().size())), Integer.class,
				riderIds(actors.riders())));
		assertEquals(0, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM riders
				WHERE id IN (%s) AND active_count > capacity
				""".formatted(placeholders(actors.riders().size())), Integer.class,
				riderIds(actors.riders())));
		assertEquals(0, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM orders order_row
				WHERE order_row.id IN (%s) AND order_row.rider_id IS NOT NULL
					AND (SELECT count(*) FROM dispatch_offers offer
						WHERE offer.order_id = order_row.id AND offer.status = 'ACCEPTED') <> 1
				""".formatted(placeholders(orders.size())), Integer.class, orders.toArray()));
		assertEquals(20, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM orders WHERE id IN (%s) AND rider_id IS NOT NULL
				""".formatted(placeholders(orders.size())), Integer.class, orders.toArray()));
		assertEquals(0, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM (
					SELECT order_id FROM dispatch_offers
					WHERE order_id IN (%s) AND status = 'ACCEPTED'
					GROUP BY order_id HAVING count(*) > 1
				) multiply_assigned
				""".formatted(placeholders(orders.size())), Integer.class, orders.toArray()));
		assertEquals(20, jdbcTemplate.queryForObject("""
				SELECT count(*) FROM dispatch_offers
				WHERE order_id IN (%s) AND status = 'ACCEPTED'
				""".formatted(placeholders(orders.size())), Integer.class, orders.toArray()),
				"riders=" + jdbcTemplate.queryForList("""
								SELECT id, active_count, capacity FROM riders WHERE id IN (%s)
								""".formatted(placeholders(actors.riders().size())), riderIds(actors.riders())));
	}

	@Test
	void deliveryAndCancellationReleaseCapacityAndOfflineSweepRedispatches() throws Exception {
		Actors actors = createActors(2, 2);
		Rider first = actors.riders().get(0);
		Rider second = actors.riders().get(1);
		updateLocation(first, BASE_LAT + 0.0001, BASE_LNG);
		updateLocation(second, BASE_LAT + 0.001, BASE_LNG);

		UUID deliveredOrder = createReadyOrder(actors);
		awaitOffer(first.id(), deliveredOrder, "PENDING");
		UUID acceptedOffer = offerId(first.id(), deliveredOrder);
		mockMvc.perform(post("/api/riders/" + first.id() + "/offers/" + acceptedOffer + "/accept")
						.header("Authorization", bearer(first.token())))
				.andExpect(status().isOk());
		assertEquals(1, riderActiveCount(first.id()));
		mockMvc.perform(post("/api/orders/" + deliveredOrder + "/status")
						.header("Authorization", bearer(first.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"PICKED_UP"}
								"""))
				.andExpect(status().isOk());
		mockMvc.perform(post("/api/orders/" + deliveredOrder + "/status")
						.header("Authorization", bearer(first.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"DELIVERED"}
								"""))
				.andExpect(status().isOk());
		mockMvc.perform(post("/api/orders/" + deliveredOrder + "/status")
						.header("Authorization", bearer(first.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"DELIVERED"}
								"""))
				.andExpect(status().isOk());
		assertEquals(0, riderActiveCount(first.id()));

		UUID cancelledOrder = createReadyOrder(actors);
		awaitOffer(first.id(), cancelledOrder, "PENDING");
		assertEquals(1, riderActiveCount(first.id()));
		mockMvc.perform(post("/api/orders/" + cancelledOrder + "/status")
						.header("Authorization", bearer(actors.restaurantToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"CANCELLED"}
								"""))
				.andExpect(status().isOk());
		assertEquals("CANCELLED", offerStatus(offerId(first.id(), cancelledOrder)));
		assertEquals(0, riderActiveCount(first.id()));

		UUID offlineOrder = createReadyOrder(actors);
		awaitOffer(first.id(), offlineOrder, "PENDING");
		UUID offlineOffer = offerId(first.id(), offlineOrder);
		jdbcTemplate.update("""
				UPDATE rider_locations
				SET updated_at = CURRENT_TIMESTAMP - INTERVAL '61 seconds', online = TRUE
				WHERE rider_id = ?
				""", first.id());
		jdbcTemplate.update("""
				UPDATE dispatch_offers
				SET expires_at = CURRENT_TIMESTAMP + INTERVAL '30 seconds'
				WHERE id = ?
				""", offlineOffer);

		Awaitility.await().atMost(Duration.ofSeconds(12)).untilAsserted(() -> {
			assertEquals("CANCELLED", offerStatus(offlineOffer));
			assertTrue(offerCount(second.id(), offlineOrder) > 0);
			assertEquals(0, riderActiveCount(first.id()));
			assertEquals(0, jdbcTemplate.queryForObject(
					"SELECT count(*) FROM rider_locations WHERE rider_id = ? AND online = TRUE",
					Integer.class, first.id()));
		});
	}

	@Test
	void outboxWorkerSchedulesRetryAfterAnEventHandlerFailure() {
		UUID aggregateId = UUID.randomUUID();
		Long eventId = jdbcTemplate.queryForObject("""
				INSERT INTO outbox_events (type, aggregate_id, payload)
				VALUES ('UNSUPPORTED_TEST_EVENT', ?, '{}'::jsonb)
				RETURNING id
				""", Long.class, aggregateId);
		Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
			assertEquals(1, jdbcTemplate.queryForObject(
					"SELECT attempts FROM outbox_events WHERE id = ?", Integer.class, eventId));
			assertEquals(0, jdbcTemplate.queryForObject(
					"SELECT count(*) FROM outbox_events WHERE id = ? AND next_attempt_at <= CURRENT_TIMESTAMP",
					Integer.class, eventId));
		});
		jdbcTemplate.update("""
				UPDATE outbox_events
				SET next_attempt_at = CURRENT_TIMESTAMP + INTERVAL '1 hour'
				WHERE id = ?
				""", eventId);
	}

	private Actors createActors(int riderCount, int capacity) throws Exception {
		String body = """
				{"riders":%d,"restaurants":1,"customers":1,
				 "near":{"lat":%.6f,"lng":%.6f},"rider_capacity":%d}
				""".formatted(riderCount, BASE_LAT, BASE_LNG, capacity);
		MvcResult result = mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isOk())
				.andReturn();
		JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
		List<Rider> riders = new ArrayList<>();
		for (JsonNode rider : json.get("riders")) {
			riders.add(new Rider(UUID.fromString(rider.get("id").asText()), rider.get("token").asText()));
		}
		return new Actors(
				riders,
				UUID.fromString(json.get("restaurants").get(0).get("id").asText()),
				json.get("restaurants").get(0).get("token").asText(),
				json.get("customers").get(0).get("token").asText());
	}

	private UUID createReadyOrder(Actors actors) throws Exception {
		UUID orderId = createPlacedOrder(actors);
		String payment = """
				{"id":"phase-three-%s","type":"payment.succeeded",
				 "data":{"order_id":"%s","amount":10.00}}
				""".formatted(UUID.randomUUID(), orderId);
		mockMvc.perform(post("/api/payments/webhook")
						.header("X-Signature", signature(payment))
						.contentType(MediaType.APPLICATION_JSON)
						.content(payment))
				.andExpect(status().isOk());
		mockMvc.perform(post("/api/orders/" + orderId + "/status")
						.header("Authorization", bearer(actors.restaurantToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"status":"READY"}
								"""))
				.andExpect(status().isOk());
		return orderId;
	}

	private UUID createPlacedOrder(Actors actors) throws Exception {
		String order = """
				{"restaurant_id":"%s","items":[{"name":"Meal","quantity":1,"unit_price":10.00}],
				 "delivery_lat":37.7,"delivery_lng":-122.4}
				""".formatted(actors.restaurantId());
		MvcResult result = mockMvc.perform(post("/api/orders")
						.header("Authorization", bearer(actors.customerToken()))
						.header("Idempotency-Key", UUID.randomUUID().toString())
						.contentType(MediaType.APPLICATION_JSON)
						.content(order))
				.andExpect(status().isCreated())
				.andReturn();
		return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
				.get("id").asText());
	}

	private void updateLocation(Rider rider, double lat, double lng) throws Exception {
		mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
						.header("Authorization", bearer(rider.token()))
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("lat", lat, "lng", lng))))
				.andExpect(status().isOk());
	}

	private void awaitOffer(UUID riderId, UUID orderId, String expectedStatus) {
		Awaitility.await().atMost(Duration.ofSeconds(8)).untilAsserted(() ->
				assertEquals(1, jdbcTemplate.queryForObject("""
						SELECT count(*) FROM dispatch_offers
						WHERE rider_id = ? AND order_id = ? AND status = ?
						""", Integer.class, riderId, orderId, expectedStatus)));
	}

	private void expireOfferNow(UUID offerId) {
		jdbcTemplate.update("""
				UPDATE dispatch_offers
				SET expires_at = clock_timestamp() - INTERVAL '1 second',
					created_at = clock_timestamp()
				WHERE id = ?
				""", offerId);
	}

	private int offerCount(UUID riderId, UUID orderId) {
		return jdbcTemplate.queryForObject("""
				SELECT count(*) FROM dispatch_offers
				WHERE rider_id = ? AND order_id = ?
				""", Integer.class, riderId, orderId);
	}

	private int liveOfferCount(UUID orderId) {
		return jdbcTemplate.queryForObject("""
				SELECT count(*) FROM dispatch_offers
				WHERE order_id = ? AND status IN ('PENDING', 'ACCEPTED')
				""", Integer.class, orderId);
	}

	private UUID offerId(UUID riderId, UUID orderId) {
		return jdbcTemplate.queryForObject("""
				SELECT id FROM dispatch_offers WHERE rider_id = ? AND order_id = ?
				""", UUID.class, riderId, orderId);
	}

	private UUID pendingOfferId(UUID riderId, UUID orderId) {
		return jdbcTemplate.queryForObject("""
				SELECT id FROM dispatch_offers
				WHERE rider_id = ? AND order_id = ? AND status = 'PENDING'
				ORDER BY created_at DESC LIMIT 1
				""", UUID.class, riderId, orderId);
	}

	private String offerStatus(UUID offerId) {
		return jdbcTemplate.queryForObject(
				"SELECT status FROM dispatch_offers WHERE id = ?", String.class, offerId);
	}

	private int riderActiveCount(UUID riderId) {
		return jdbcTemplate.queryForObject(
				"SELECT active_count FROM riders WHERE id = ?", Integer.class, riderId);
	}

	private void cleanupTestDispatchState() {
		jdbcTemplate.update("""
				UPDATE dispatch_offers
				SET status = 'CANCELLED', responded_at = CURRENT_TIMESTAMP
				WHERE status IN ('PENDING', 'ACCEPTED')
				""");
		jdbcTemplate.update("UPDATE riders SET active_count = 0");
		jdbcTemplate.update("""
				UPDATE orders SET status = 'CANCELLED', rider_id = NULL,
					updated_at = CURRENT_TIMESTAMP
				WHERE status = 'READY'
				""");
		jdbcTemplate.update("""
				UPDATE outbox_events SET processed_at = CURRENT_TIMESTAMP
				WHERE processed_at IS NULL
				""");
		jdbcTemplate.update("UPDATE rider_locations SET online = FALSE WHERE online = TRUE");
	}

	private Object[] riderIds(List<Rider> riders) {
		return riders.stream().map(Rider::id).toArray();
	}

	private String placeholders(int count) {
		return String.join(",", java.util.Collections.nCopies(count, "?"));
	}

	private String signature(String body) {
		long timestamp = Instant.now().getEpochSecond();
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			mac.update(Long.toString(timestamp).getBytes(StandardCharsets.US_ASCII));
			mac.update((byte) '.');
			mac.update(body.getBytes(StandardCharsets.UTF_8));
			return "t=" + timestamp + ",v1=" + java.util.HexFormat.of().formatHex(mac.doFinal());
		} catch (java.security.GeneralSecurityException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private String createAdminToken() {
		UUID adminId = UUID.randomUUID();
		jdbcTemplate.update("""
				INSERT INTO users (id, email, password_hash, role)
				VALUES (?, ?, 'unused', 'admin')
				""", adminId, "admin-" + adminId + "@phase-three.test");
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

	private String bearer(String token) {
		return "Bearer " + token;
	}

	private record Rider(UUID id, String token) {
	}

	private record OfferAssignment(UUID offerId, UUID riderId) {
	}

	private record Actors(
			List<Rider> riders,
			UUID restaurantId,
			String restaurantToken,
			String customerToken) {
	}
}
