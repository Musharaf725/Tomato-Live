package com.tomatolive.orders.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.time.Instant;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.orders.repo.OrderRepository;
import com.tomatolive.orders.repo.OrderRepository.OrderRecord;
import com.tomatolive.tracking.domain.TrackingEvents.OrderStatusChanged;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class PaymentWebhookService {

	private static final Pattern SIGNATURE_PATTERN = Pattern.compile("^t=(\\d+),v1=([0-9a-fA-F]{64})$");
	private static final long MAX_CLOCK_SKEW_SECONDS = 300;

	private final OrderRepository orderRepository;
	private final ObjectMapper objectMapper;
	private final byte[] webhookSecret;
	private final ApplicationEventPublisher eventPublisher;

	public PaymentWebhookService(
			OrderRepository orderRepository,
			ObjectMapper objectMapper,
			ApplicationEventPublisher eventPublisher,
			@Value("${app.payments.webhook-secret}") String webhookSecret) {
		this.orderRepository = orderRepository;
		this.objectMapper = objectMapper;
		this.eventPublisher = eventPublisher;
		this.webhookSecret = webhookSecret.getBytes(StandardCharsets.UTF_8);
	}

	@Transactional
	public String receive(String signature, byte[] rawBody) {
		long timestamp = verifySignature(signature, rawBody);
		long now = Instant.now().getEpochSecond();
		if (timestamp < now - MAX_CLOCK_SKEW_SECONDS || timestamp > now + MAX_CLOCK_SKEW_SECONDS) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "STALE_SIGNATURE",
					"Webhook signature timestamp is outside the allowed window");
		}

		JsonNode event;
		try {
			event = objectMapper.readTree(rawBody);
		} catch (JacksonException exception) {
			throw malformedEvent();
		}
		String eventId = textValue(event, "id");
		String type = textValue(event, "type");
		if (eventId == null || eventId.isBlank() || eventId.length() > 255 || type == null || type.isBlank()) {
			throw malformedEvent();
		}
		if (!"payment.succeeded".equals(type)) {
			return "ignored";
		}
		if (orderRepository.paymentEventExists(eventId)) {
			return "duplicate";
		}

		JsonNode data = event.get("data");
		if (data == null || data.get("order_id") == null || !data.get("order_id").isTextual()
				|| data.get("amount") == null || !data.get("amount").isNumber()) {
			throw malformedEvent();
		}
		UUID orderId;
		try {
			orderId = UUID.fromString(data.get("order_id").asText());
		} catch (IllegalArgumentException exception) {
			throw malformedEvent();
		}
		BigDecimal amount = data.get("amount").decimalValue();
		OrderRecord order = orderRepository.findOrder(orderId)
				.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
						"Payment references an unknown order"));
		if (amount.compareTo(order.total()) != 0) {
			throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "PAYMENT_AMOUNT_MISMATCH",
					"Payment amount does not match the order total");
		}

		if (orderRepository.insertPaymentEvent(eventId, orderId, amount) == 0) {
			return "duplicate";
		}
		if (!order.status().equals("CANCELLED")) {
			int updated = orderRepository.markPaidAndAcceptPlacedOrder(orderId);
			if (updated > 0 && order.status().equals("PLACED")) {
				orderRepository.insertHistory(orderId, "PLACED", "ACCEPTED", null);
				eventPublisher.publishEvent(new OrderStatusChanged(orderId, "ACCEPTED", Instant.now()));
			}
		}
		return "processed";
	}

	private long verifySignature(String signature, byte[] rawBody) {
		if (signature == null) {
			throw malformedSignature();
		}
		Matcher matcher = SIGNATURE_PATTERN.matcher(signature);
		if (!matcher.matches()) {
			throw malformedSignature();
		}
		long timestamp;
		try {
			timestamp = Long.parseLong(matcher.group(1));
		} catch (NumberFormatException exception) {
			throw malformedSignature();
		}

		byte[] supplied;
		try {
			supplied = java.util.HexFormat.of().parseHex(matcher.group(2));
		} catch (IllegalArgumentException exception) {
			throw malformedSignature();
		}
		byte[] expected = sign(timestamp, rawBody);
		if (!MessageDigest.isEqual(expected, supplied)) {
			throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE",
					"Webhook signature is invalid");
		}
		return timestamp;
	}

	private byte[] sign(long timestamp, byte[] rawBody) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(webhookSecret, "HmacSHA256"));
			mac.update(Long.toString(timestamp).getBytes(StandardCharsets.US_ASCII));
			mac.update((byte) '.');
			mac.update(rawBody);
			return mac.doFinal();
		} catch (GeneralSecurityException exception) {
			throw new IllegalStateException("HMAC-SHA256 is not available", exception);
		}
	}

	private String textValue(JsonNode node, String field) {
		JsonNode value = node == null ? null : node.get(field);
		return value != null && value.isTextual() ? value.asText() : null;
	}

	private ApiException malformedSignature() {
		return new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_SIGNATURE",
				"X-Signature must use t=<unix seconds>,v1=<hex HMAC-SHA256>");
	}

	private ApiException malformedEvent() {
		return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_WEBHOOK_EVENT",
				"Payment webhook event is malformed");
	}
}
