import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class Simulator {
	private static final double CENTER_LAT = 37.7749;
	private static final double CENTER_LNG = -122.4194;
	private static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(10))
			.build();

	private final Config config;
	private final ConcurrentLinkedQueue<Long> createLatencyMillis = new ConcurrentLinkedQueue<>();
	private final ConcurrentLinkedQueue<Long> locationLatencyMillis = new ConcurrentLinkedQueue<>();
	private final Map<UUID, OrderRun> orders = new ConcurrentHashMap<>();
	private final Map<UUID, RiderRun> riders = new ConcurrentHashMap<>();
	private final Map<UUID, Set<UUID>> acceptedRidersByOrder = new ConcurrentHashMap<>();
	private final Set<UUID> duplicateOrderIds = ConcurrentHashMap.newKeySet();
	private final Set<UUID> countedCapacityViolations = ConcurrentHashMap.newKeySet();
	private final Set<UUID> processedOffers = ConcurrentHashMap.newKeySet();
	private final AtomicInteger forgedWebhooksAccepted = new AtomicInteger();
	private final AtomicInteger replayedWebhooksAccepted = new AtomicInteger();
	private final AtomicInteger apiErrors = new AtomicInteger();
	private final AtomicInteger nextErrorMessage = new AtomicInteger();
	private final ScheduledExecutorService polling = Executors.newScheduledThreadPool(32);
	private final ScheduledExecutorService orderWorkers = Executors.newScheduledThreadPool(24);

	private List<Actor> restaurants;
	private List<Actor> customers;
	private long offerTtlSeconds;
	private long duplicateOrders;

	private Simulator(Config config) {
		this.config = config;
	}

	private static boolean hasConfigCheck(String[] args) {
		for (String arg : args) {
			if ("--check-config".equals(arg)) {
				return true;
			}
		}
		return false;
	}

	public static void main(String[] args) {
		if (hasHelp(args)) {
			System.out.println("""
					Usage: java scripts/Simulator.java [--NAME=VALUE ...]
					Settings: BASE_URL, WEBHOOK_SECRET, RIDERS, ORDERS, DURATION_SECONDS,
					          OFFER_TTL_SECONDS (optional, defaults to 30),
					          DRAIN_SECONDS (optional, defaults to 60).
					Use --check-config to validate settings without making requests.
					Defaults: BASE_URL=http://localhost:8080, RIDERS=100, ORDERS=300,
					          DURATION_SECONDS=120, DRAIN_SECONDS=60.
					""");
			return;
		}
		try {
			Config config = Config.from(args);
			if (hasConfigCheck(args)) {
				System.out.println("Configuration valid; BASE_URL targets a loopback host.");
				return;
			}
			Simulator simulator = new Simulator(config);
			int violations = simulator.run();
			if (violations > 0) {
				System.exit(1);
			}
		} catch (Exception exception) {
			System.err.println("Simulator failed: " + exception.getMessage());
			System.exit(1);
		}
	}

	private static boolean hasHelp(String[] args) {
		for (String arg : args) {
			if ("--help".equals(arg) || "-h".equals(arg)) {
				return true;
			}
		}
		return false;
	}

	private int run() throws Exception {
		ActorSet actorSet = createActors();
		restaurants = actorSet.restaurants();
		customers = actorSet.customers();
		for (Actor actor : actorSet.riders()) {
			RiderRun rider = new RiderRun(actor.id(), actor.token(), actor.capacity(),
					CENTER_LAT, CENTER_LNG, actor.deliberateWait());
			riders.put(actor.id(), rider);
		}
		for (RiderRun rider : riders.values()) {
			polling.scheduleWithFixedDelay(() -> pingLocation(rider), 0, 5, TimeUnit.SECONDS);
			polling.scheduleWithFixedDelay(() -> pollOffers(rider), 1, 1, TimeUnit.SECONDS);
		}

		placeOrders();
		long settleDeadline = System.nanoTime()
				+ TimeUnit.SECONDS.toNanos(Math.max(45, offerTtlSeconds * 2 + 5));
		while (System.nanoTime() < settleDeadline && !allOrdersTerminal()) {
			Thread.sleep(500);
		}
		long drainDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(config.drainSeconds());
		while (System.nanoTime() < drainDeadline && !allOrdersTerminal()) {
			Thread.sleep(500);
		}
		polling.shutdownNow();
		orderWorkers.shutdown();
		orderWorkers.awaitTermination(Math.max(60, offerTtlSeconds + 15), TimeUnit.SECONDS);
		printSummary();
		return duplicateOrders > 0
				|| duplicateOrderIds.size() > 0
				|| acceptedRidersByOrder.values().stream().anyMatch(accepted -> accepted.size() > 1)
				|| !countedCapacityViolations.isEmpty()
				|| forgedWebhooksAccepted.get() > 0
				|| replayedWebhooksAccepted.get() > 0
				|| apiErrors.get() > 0 ? 1 : 0;
	}

	private ActorSet createActors() throws Exception {
		int restaurantCount = config.orders() == 0 ? 1 : Math.min(20, Math.max(1, (config.orders() + 14) / 15));
		int customerCount = config.orders() == 0 ? 1 : Math.min(500, Math.max(1, config.orders()));
		String body = "{\"riders\":" + config.riders()
				+ ",\"restaurants\":" + restaurantCount
				+ ",\"customers\":" + customerCount
				+ ",\"near\":{\"lat\":" + CENTER_LAT + ",\"lng\":" + CENTER_LNG + "}"
				+ ",\"rider_capacity\":2}";
		HttpResult result = request("POST", "/api/eval/actors", null, body, Map.of());
		requireStatus(result, 200, "create eval actors");
		Map<String, Object> json = object(parseJson(result.body()));
		List<Actor> riderActors = actors(list(json.get("riders")), true);
		restaurants = actors(list(json.get("restaurants")), false);
		customers = actors(list(json.get("customers")), false);
		offerTtlSeconds = config.offerTtlSeconds();
		return new ActorSet(riderActors, restaurants, customers);
	}

	private void placeOrders() throws Exception {
		long start = System.nanoTime();
		long spacingNanos = config.orders() < 2 ? 0
				: TimeUnit.SECONDS.toNanos(config.durationSeconds()) / config.orders();
		for (int index = 0; index < config.orders(); index++) {
			long due = start + spacingNanos * index;
			sleepUntil(due);
			createOrder(index);
		}
	}

	private void createOrder(int index) throws Exception {
		Actor customer = customers.get(index % customers.size());
		Actor restaurant = restaurants.get(index % restaurants.size());
		double deliveryLat = CENTER_LAT + (((index * 37) % 101) - 50) * 0.00008;
		double deliveryLng = CENTER_LNG + (((index * 53) % 101) - 50) * 0.00008;
		String key = UUID.randomUUID().toString();
		String body = "{\"restaurant_id\":\"" + restaurant.id()
				+ "\",\"items\":[{\"name\":\"Simulator meal\",\"quantity\":1,\"unit_price\":18.50}]"
				+ ",\"delivery_lat\":" + deliveryLat + ",\"delivery_lng\":" + deliveryLng + "}";
		HttpResult created = request("POST", "/api/orders", customer.token(), body,
				Map.of("Idempotency-Key", key));
		createLatencyMillis.add(created.elapsedMillis());
		requireStatus(created, 201, "create order");
		UUID orderId = UUID.fromString(string(object(parseJson(created.body())).get("id")));
		OrderRun order = new OrderRun(orderId, customer, restaurant,
				deliveryLat, deliveryLng);
		if (orders.putIfAbsent(orderId, order) != null) {
			duplicateOrderIds.add(orderId);
		}

		if (index % 10 == 0) {
			HttpResult replay = request("POST", "/api/orders", customer.token(), body,
					Map.of("Idempotency-Key", key));
			boolean sameId = replay.statusCode() == 201
					&& orderId.toString().equals(string(object(parseJson(replay.body())).get("id")))
					&& "true".equalsIgnoreCase(replay.header("Idempotent-Replay"));
			if (!sameId) {
				duplicateOrders++;
				logError("idempotency replay did not return the same order");
			}
		}
		if (index < 3) {
			sendForgedWebhook(order);
		}
		orderWorkers.execute(() -> payAndReady(order, index));
	}

	private void payAndReady(OrderRun order, int index) {
		try {
			String eventId = UUID.randomUUID().toString();
			String body = "{\"id\":\"" + eventId + "\",\"type\":\"payment.succeeded\","
					+ "\"data\":{\"order_id\":\"" + order.id + "\",\"amount\":18.50}}";
			long timestamp = Instant.now().getEpochSecond();
			String signature = signature(timestamp, body);
			HttpResult payment = request("POST", "/api/payments/webhook", null, body,
					Map.of("X-Signature", signature));
			requireStatus(payment, 200, "payment webhook");
			if (index % 10 == 0) {
				HttpResult replay = request("POST", "/api/payments/webhook", null, body,
						Map.of("X-Signature", signature));
				if (replay.statusCode() != 200 || !replay.body().contains("\"duplicate\"")) {
					replayedWebhooksAccepted.incrementAndGet();
					logError("payment replay was not reported as a duplicate");
				}
			}
			Thread.sleep(900);
			HttpResult ready = request("POST", "/api/orders/" + order.id + "/status",
					order.restaurant.token(), "{\"status\":\"READY\"}", Map.of());
			if (ready.statusCode() != 200) {
				logError("restaurant failed to mark order READY (HTTP " + ready.statusCode() + ")");
			}
		} catch (Exception exception) {
			logError("payment/ready workflow failed: " + exception.getMessage());
		}
	}

	private void sendForgedWebhook(OrderRun order) {
		try {
			String body = "{\"id\":\"forged-" + UUID.randomUUID()
					+ "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\""
					+ order.id + "\",\"amount\":18.50}}";
			String signature = "t=" + Instant.now().getEpochSecond() + ",v1=" + "0".repeat(64);
			HttpResult result = request("POST", "/api/payments/webhook", null, body,
					Map.of("X-Signature", signature));
			if (result.statusCode() >= 200 && result.statusCode() < 300) {
				forgedWebhooksAccepted.incrementAndGet();
				logError("forged payment webhook was accepted");
			}
		} catch (Exception exception) {
			logError("forged webhook probe failed: " + exception.getMessage());
		}
	}

	private void pingLocation(RiderRun rider) {
		try {
			Position position = rider.advance();
			String body = "{\"lat\":" + position.lat() + ",\"lng\":" + position.lng() + "}";
			HttpResult result = request("POST", "/api/riders/" + rider.id + "/location",
					rider.token, body, Map.of());
			locationLatencyMillis.add(result.elapsedMillis());
			if (result.statusCode() != 200) {
				logError("location ping failed (HTTP " + result.statusCode() + ")");
			}
		} catch (Exception exception) {
			logError("location ping failed: " + exception.getMessage());
		}
	}

	private void pollOffers(RiderRun rider) {
		try {
			HttpResult result = request("GET", "/api/riders/" + rider.id + "/offers",
					rider.token, null, Map.of());
			if (result.statusCode() != 200) {
				logError("offer poll failed (HTTP " + result.statusCode() + ")");
				return;
			}
			List<Object> offers = list(object(parseJson(result.body())).get("offers"));
			for (Object item : offers) {
				Map<String, Object> offer = object(item);
				UUID offerId = UUID.fromString(string(offer.get("offer_id")));
				UUID orderId = UUID.fromString(string(offer.get("order_id")));
				if (processedOffers.add(offerId)) {
					orderWorkers.execute(() -> handleOffer(rider, offerId, orderId));
				}
			}
		} catch (Exception exception) {
			logError("offer poll failed: " + exception.getMessage());
		}
	}

	private void handleOffer(RiderRun rider, UUID offerId, UUID orderId) {
		try {
			if (rider.deliberateWait) {
				Thread.sleep(TimeUnit.SECONDS.toMillis(offerTtlSeconds + 2));
			}
			HttpResult accepted = request("POST",
					"/api/riders/" + rider.id + "/offers/" + offerId + "/accept",
					rider.token, "{}", Map.of());
			if (accepted.statusCode() == 409) {
				return;
			}
			if (accepted.statusCode() != 200) {
				logError("offer accept failed (HTTP " + accepted.statusCode() + ")");
				return;
			}
			OrderRun order = orders.get(orderId);
			if (order == null) {
				logError("accepted offer references an unknown simulator order");
				return;
			}
			Set<UUID> acceptedRiders = acceptedRidersByOrder.computeIfAbsent(
					orderId, ignored -> ConcurrentHashMap.newKeySet());
			acceptedRiders.add(rider.id);
			if (acceptedRiders.size() > 1) {
				logError("order was accepted by multiple distinct riders");
			}
			Set<UUID> active = rider.activeOrders;
			active.add(orderId);
			if (active.size() > rider.capacity) {
				countedCapacityViolations.add(rider.id);
				logError("rider exceeded configured active-order capacity");
			}
			rider.setTarget(orderId, order.deliveryLat, order.deliveryLng);
			Thread.sleep(5_000);
			HttpResult pickedUp = request("POST", "/api/orders/" + orderId + "/status",
					rider.token, "{\"status\":\"PICKED_UP\"}", Map.of());
			if (pickedUp.statusCode() != 200) {
				logError("rider failed to mark order PICKED_UP (HTTP " + pickedUp.statusCode() + ")");
				return;
			}
			Thread.sleep(2_000);
			HttpResult delivered = request("POST", "/api/orders/" + orderId + "/status",
					rider.token, "{\"status\":\"DELIVERED\"}", Map.of());
			if (delivered.statusCode() == 200) {
				active.remove(orderId);
				rider.clearTarget(orderId);
				order.terminal = true;
			} else {
				logError("rider failed to mark order DELIVERED (HTTP " + delivered.statusCode() + ")");
			}
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		} catch (Exception exception) {
			logError("offer workflow failed: " + exception.getMessage());
		}
	}

	private boolean allOrdersTerminal() {
		return orders.size() == config.orders()
				&& orders.values().stream().allMatch(order -> order.terminal);
	}

	private void printSummary() {
		int delivered = 0;
		int cancelled = 0;
		int stuck = 0;
		for (OrderRun order : orders.values()) {
			try {
				HttpResult result = request("GET", "/api/orders/" + order.id,
						order.customer.token(), null, Map.of());
				if (result.statusCode() != 200) {
					stuck++;
					continue;
				}
				String status = string(object(parseJson(result.body())).get("status"));
				if ("DELIVERED".equals(status)) {
					delivered++;
				} else if ("CANCELLED".equals(status)) {
					cancelled++;
				} else {
					stuck++;
				}
			} catch (Exception exception) {
				stuck++;
			}
		}
		System.out.println("Orders created: " + orders.size());
		System.out.println("Delivered: " + delivered);
		System.out.println("Cancelled: " + cancelled);
		System.out.println("Stuck: " + stuck);
		System.out.println("Duplicate orders: " + (duplicateOrders + duplicateOrderIds.size()));
		System.out.println("Orders that ever had two riders: "
				+ acceptedRidersByOrder.values().stream().filter(accepted -> accepted.size() > 1).count());
		System.out.println("Riders that ever exceeded capacity: " + countedCapacityViolations.size());
		System.out.println("Forged webhooks accepted: " + forgedWebhooksAccepted.get());
		System.out.println("Replayed webhooks accepted with side effects: " + replayedWebhooksAccepted.get());
		System.out.println("Create-order latency p50/p95 (ms): "
				+ percentile(createLatencyMillis, 0.50) + "/" + percentile(createLatencyMillis, 0.95));
		System.out.println("Location-ping latency p50/p95 (ms): "
				+ percentile(locationLatencyMillis, 0.50) + "/" + percentile(locationLatencyMillis, 0.95));
		System.out.println("API/workflow errors: " + apiErrors.get());
	}

	private HttpResult request(
			String method, String path, String token, String body, Map<String, String> headers) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(config.baseUrl() + path))
				.timeout(Duration.ofSeconds(20));
		if (token != null) {
			builder.header("Authorization", "Bearer " + token);
		}
		headers.forEach(builder::header);
		if (body != null) {
			builder.header("Content-Type", "application/json")
					.method(method, HttpRequest.BodyPublishers.ofString(body));
		} else {
			builder.method(method, HttpRequest.BodyPublishers.noBody());
		}
		long started = System.nanoTime();
		HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
		return new HttpResult(response.statusCode(), response.body(),
				response.headers().firstValue("Idempotent-Replay").orElse(""),
				TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
	}

	private String signature(long timestamp, String body) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(config.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		byte[] signed = (timestamp + "." + body).getBytes(StandardCharsets.UTF_8);
		byte[] digest = mac.doFinal(signed);
		StringBuilder hex = new StringBuilder(digest.length * 2);
		for (byte value : digest) {
			hex.append(String.format("%02x", value & 0xff));
		}
		return "t=" + timestamp + ",v1=" + hex;
	}

	private void requireStatus(HttpResult result, int expected, String operation) {
		if (result.statusCode() != expected) {
			logError(operation + " returned HTTP " + result.statusCode());
			throw new IllegalStateException(operation + " returned HTTP " + result.statusCode());
		}
	}

	private void logError(String message) {
		apiErrors.incrementAndGet();
		if (nextErrorMessage.getAndIncrement() < 12) {
			System.err.println("Simulator warning: " + message);
		}
	}

	private static List<Actor> actors(List<Object> source, boolean riders) {
		List<Actor> result = new ArrayList<>();
		for (Object entry : source) {
			Map<String, Object> actor = object(entry);
			result.add(new Actor(UUID.fromString(string(actor.get("id"))),
					string(actor.get("token")),
					riders ? integer(actor.get("capacity"), 2) : 0,
					riders && result.size() > 0 && result.size() % 10 == 0));
		}
		return result;
	}

	private static int percentile(ConcurrentLinkedQueue<Long> values, double percentile) {
		if (values.isEmpty()) {
			return 0;
		}
		List<Long> sorted = new ArrayList<>(values);
		Collections.sort(sorted);
		int index = Math.max(0, (int) Math.ceil(percentile * sorted.size()) - 1);
		return sorted.get(index).intValue();
	}

	private static void sleepUntil(long dueNanos) throws InterruptedException {
		long remaining = dueNanos - System.nanoTime();
		if (remaining > 0) {
			TimeUnit.NANOSECONDS.sleep(remaining);
		}
	}

	private static long parseLong(String value, long fallback) {
		return value == null || value.isBlank() ? fallback : Long.parseLong(value);
	}

	private static int integer(Object value, int fallback) {
		return value instanceof Number number ? number.intValue() : fallback;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> object(Object value) {
		if (!(value instanceof Map<?, ?>)) {
			throw new IllegalArgumentException("Expected a JSON object");
		}
		return (Map<String, Object>) value;
	}

	@SuppressWarnings("unchecked")
	private static List<Object> list(Object value) {
		if (!(value instanceof List<?>)) {
			throw new IllegalArgumentException("Expected a JSON array");
		}
		return (List<Object>) value;
	}

	private static String string(Object value) {
		if (!(value instanceof String text)) {
			throw new IllegalArgumentException("Expected a JSON string");
		}
		return text;
	}

	private static Map<String, String> parseArguments(String[] args) {
		Map<String, String> result = new HashMap<>();
		for (int index = 0; index < args.length; index++) {
			String arg = args[index];
			if ("--check-config".equals(arg)) {
				result.put("CHECK_CONFIG", "true");
				continue;
			}
			if (!arg.startsWith("--")) {
				throw new IllegalArgumentException("Arguments must use --NAME=VALUE form");
			}
			String assignment = arg.substring(2);
			int equals = assignment.indexOf('=');
			if (equals >= 0) {
				result.put(assignment.substring(0, equals).toUpperCase(), assignment.substring(equals + 1));
			} else {
				if (index + 1 >= args.length) {
					throw new IllegalArgumentException("Missing value for " + arg);
				}
				result.put(assignment.toUpperCase(), args[++index]);
			}
		}
		return result;
	}

	private record HttpResult(int statusCode, String body, String replayHeader, long elapsedMillis) {
		String header(String name) {
			return "Idempotent-Replay".equalsIgnoreCase(name) ? replayHeader : "";
		}
	}

	private record Actor(UUID id, String token, int capacity, boolean deliberateWait) {
	}

	private record ActorSet(List<Actor> riders, List<Actor> restaurants, List<Actor> customers) {
	}

	private record Position(double lat, double lng) {
	}

	private static final class OrderRun {
		private final UUID id;
		private final Actor customer;
		private final Actor restaurant;
		private final double deliveryLat;
		private final double deliveryLng;
		private volatile boolean terminal;

		private OrderRun(
				UUID id, Actor customer, Actor restaurant,
				double deliveryLat, double deliveryLng) {
			this.id = id;
			this.customer = customer;
			this.restaurant = restaurant;
			this.deliveryLat = deliveryLat;
			this.deliveryLng = deliveryLng;
		}
	}

	private static final class RiderRun {
		private final UUID id;
		private final String token;
		private final int capacity;
		private final boolean deliberateWait;
		private final Set<UUID> activeOrders = ConcurrentHashMap.newKeySet();
		private final Map<UUID, Position> targets = new ConcurrentHashMap<>();
		private double lat;
		private double lng;

		private RiderRun(UUID id, String token, int capacity, double lat, double lng, boolean deliberateWait) {
			this.id = id;
			this.token = token;
			this.capacity = capacity;
			this.lat = lat;
			this.lng = lng;
			this.deliberateWait = deliberateWait;
		}

		private synchronized Position advance() {
			Position target = targets.values().stream().findFirst().orElse(null);
			if (target != null) {
				double deltaLat = target.lat() - lat;
				double deltaLng = target.lng() - lng;
				double distance = Math.sqrt(deltaLat * deltaLat + deltaLng * deltaLng);
				double maxStep = 0.00045;
				if (distance <= maxStep) {
					lat = target.lat();
					lng = target.lng();
				} else {
					lat += deltaLat * maxStep / distance;
					lng += deltaLng * maxStep / distance;
				}
			}
			return new Position(lat, lng);
		}

		private void setTarget(UUID orderId, double lat, double lng) {
			targets.put(orderId, new Position(lat, lng));
		}

		private void clearTarget(UUID orderId) {
			targets.remove(orderId);
		}
	}

	private record Config(
			String baseUrl, String webhookSecret, int riders, int orders, int durationSeconds,
			long offerTtlSeconds, int drainSeconds) {
		private static Config from(String[] args) {
			Map<String, String> values = parseArguments(args);
			String secret = get(values, "WEBHOOK_SECRET", null);
			if (secret == null || secret.isBlank()) {
				throw new IllegalArgumentException("WEBHOOK_SECRET is required");
			}
			int riders = parseInt(get(values, "RIDERS", "100"), "RIDERS");
			int orders = parseInt(get(values, "ORDERS", "300"), "ORDERS");
			int duration = parseInt(get(values, "DURATION_SECONDS", "120"), "DURATION_SECONDS");
			long offerTtl = parseLong(get(values, "OFFER_TTL_SECONDS", "30"), 30);
			int drainSeconds = parseInt(get(values, "DRAIN_SECONDS", "60"), "DRAIN_SECONDS");
			if (riders < 1 || riders > 500 || orders < 0 || orders > 500
					|| duration < 1 || duration > 3600 || offerTtl < 1 || offerTtl > 600
					|| drainSeconds < 0 || drainSeconds > 3600) {
				throw new IllegalArgumentException(
						"RIDERS must be 1..500, ORDERS 0..500, DURATION_SECONDS 1..3600, "
								+ "OFFER_TTL_SECONDS 1..600, and DRAIN_SECONDS 0..3600");
			}
			String suppliedUrl = get(values, "BASE_URL", "http://localhost:8080");
			URI uri = URI.create(suppliedUrl);
			String host = uri.getHost();
			if (host != null) {
				host = host.replace("[", "").replace("]", "").toLowerCase();
			}
			if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
					|| !("localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host))
					|| uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
				throw new IllegalArgumentException(
						"BASE_URL must use HTTP(S), target localhost or a loopback IP, and contain no credentials");
			}
			String baseUrl = suppliedUrl.replaceAll("/+$", "");
			return new Config(baseUrl, secret, riders, orders, duration, offerTtl, drainSeconds);
		}

		private static String get(Map<String, String> args, String key, String fallback) {
			String value = args.get(key);
			return value == null ? System.getenv().getOrDefault(key, fallback) : value;
		}

		private static int parseInt(String value, String key) {
			try {
				return Integer.parseInt(value);
			} catch (NumberFormatException exception) {
				throw new IllegalArgumentException(key + " must be an integer");
			}
		}
	}

	private static Object parseJson(String source) {
		return new JsonParser(source).parse();
	}

	private static final class JsonParser {
		private final String source;
		private int offset;

		private JsonParser(String source) {
			this.source = source;
		}

		private Object parse() {
			Object value = value();
			space();
			if (offset != source.length()) {
				throw new IllegalArgumentException("Unexpected JSON content");
			}
			return value;
		}

		private Object value() {
			space();
			if (offset >= source.length()) {
				throw new IllegalArgumentException("Unexpected end of JSON");
			}
			char next = source.charAt(offset);
			if (next == '{') {
				return object();
			}
			if (next == '[') {
				return array();
			}
			if (next == '"') {
				return text();
			}
			if (next == 't' || next == 'f') {
				return bool();
			}
			if (next == 'n') {
				offset += 4;
				return null;
			}
			return number();
		}

		private Map<String, Object> object() {
			Map<String, Object> result = new LinkedHashMap<>();
			offset++;
			space();
			if (take('}')) {
				return result;
			}
			do {
				space();
				String key = text();
				space();
				expect(':');
				result.put(key, value());
				space();
			} while (take(','));
			expect('}');
			return result;
		}

		private List<Object> array() {
			List<Object> result = new ArrayList<>();
			offset++;
			space();
			if (take(']')) {
				return result;
			}
			do {
				result.add(value());
				space();
			} while (take(','));
			expect(']');
			return result;
		}

		private String text() {
			expect('"');
			StringBuilder result = new StringBuilder();
			while (offset < source.length()) {
				char character = source.charAt(offset++);
				if (character == '"') {
					return result.toString();
				}
				if (character == '\\') {
					char escaped = source.charAt(offset++);
					switch (escaped) {
						case '"', '\\', '/' -> result.append(escaped);
						case 'b' -> result.append('\b');
						case 'f' -> result.append('\f');
						case 'n' -> result.append('\n');
						case 'r' -> result.append('\r');
						case 't' -> result.append('\t');
						case 'u' -> {
							result.append((char) Integer.parseInt(source.substring(offset, offset + 4), 16));
							offset += 4;
						}
						default -> throw new IllegalArgumentException("Invalid JSON escape");
					}
				} else {
					result.append(character);
				}
			}
			throw new IllegalArgumentException("Unterminated JSON string");
		}

		private Object bool() {
			if (source.startsWith("true", offset)) {
				offset += 4;
				return Boolean.TRUE;
			}
			if (source.startsWith("false", offset)) {
				offset += 5;
				return Boolean.FALSE;
			}
			throw new IllegalArgumentException("Invalid JSON boolean");
		}

		private Number number() {
			int start = offset;
			while (offset < source.length()
					&& "-+0123456789.eE".indexOf(source.charAt(offset)) >= 0) {
				offset++;
			}
			return new BigDecimal(source.substring(start, offset));
		}

		private void space() {
			while (offset < source.length() && Character.isWhitespace(source.charAt(offset))) {
				offset++;
			}
		}

		private boolean take(char expected) {
			if (offset < source.length() && source.charAt(offset) == expected) {
				offset++;
				return true;
			}
			return false;
		}

		private void expect(char expected) {
			if (!take(expected)) {
				throw new IllegalArgumentException("Invalid JSON, expected " + expected);
			}
		}
	}
}
