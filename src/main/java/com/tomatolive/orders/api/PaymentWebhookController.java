package com.tomatolive.orders.api;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.orders.service.PaymentWebhookService;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments")
public class PaymentWebhookController {

	private final PaymentWebhookService paymentWebhookService;

	public PaymentWebhookController(PaymentWebhookService paymentWebhookService) {
		this.paymentWebhookService = paymentWebhookService;
	}

	@PostMapping(path = "/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "Receive a payment webhook",
			description = "Public provider callback. X-Signature is t=<unix seconds>,v1=<hex HMAC-SHA256(secret, \"<t>.<raw body>\")>. Sign the exact request-body bytes. Timestamps outside a five-minute window are rejected. Duplicate event IDs return status duplicate.",
			security = {})
	@ApiResponse(responseCode = "200", description = "Webhook processed, ignored, or recognized as a duplicate",
			content = @Content(mediaType = "application/json",
					schema = @Schema(implementation = PaymentWebhookResponse.class),
					examples = {
							@ExampleObject(name = "processed", value = "{\"status\":\"processed\"}"),
							@ExampleObject(name = "duplicate", value = "{\"status\":\"duplicate\"}"),
							@ExampleObject(name = "ignored", value = "{\"status\":\"ignored\"}")
					}))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(
			content = @Content(mediaType = "application/json",
					examples = @ExampleObject(value = "{\"id\":\"evt_123\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"11111111-2222-4333-8444-555555555555\",\"amount\":24.50}}")))
	public PaymentWebhookResponse receive(
			@Parameter(name = "X-Signature", in = io.swagger.v3.oas.annotations.enums.ParameterIn.HEADER,
					required = true,
					description = "Signature format: t=<unix seconds>,v1=<hex HMAC-SHA256(WEBHOOK_SECRET, \"<t>.<raw body>\")>.",
					example = "t=1766500000,v1=<64-character-hex-digest>")
			@RequestHeader(value = "X-Signature", required = false) String signature,
			@RequestBody byte[] rawBody) {
		return new PaymentWebhookResponse(paymentWebhookService.receive(signature, rawBody));
	}
}
