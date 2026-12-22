package com.tomatolive.orders.api;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomatolive.orders.service.PaymentWebhookService;

@RestController
@RequestMapping("/api/payments")
public class PaymentWebhookController {

	private final PaymentWebhookService paymentWebhookService;

	public PaymentWebhookController(PaymentWebhookService paymentWebhookService) {
		this.paymentWebhookService = paymentWebhookService;
	}

	@PostMapping(path = "/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
	public PaymentWebhookResponse receive(
			@RequestHeader(value = "X-Signature", required = false) String signature,
			@RequestBody byte[] rawBody) {
		return new PaymentWebhookResponse(paymentWebhookService.receive(signature, rawBody));
	}
}
