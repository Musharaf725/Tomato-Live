package com.tomatolive.auth.service;

import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class RequiredSecrets {

	private final String jwtSecret;
	private final String webhookSecret;

	public RequiredSecrets(
			@Value("${app.security.jwt-secret:}") String jwtSecret,
			@Value("${app.payments.webhook-secret:}") String webhookSecret) {
		if (jwtSecret == null || jwtSecret.isBlank()) {
			throw new IllegalStateException("JWT_SECRET is required");
		}
		if (jwtSecret.length() < 32 || jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
			throw new IllegalStateException("JWT_SECRET must contain at least 32 characters for HS256");
		}
		if (webhookSecret == null || webhookSecret.isBlank()) {
			throw new IllegalStateException("WEBHOOK_SECRET is required");
		}
		this.jwtSecret = jwtSecret;
		this.webhookSecret = webhookSecret;
	}

	public String jwtSecret() {
		return jwtSecret;
	}

	public String webhookSecret() {
		return webhookSecret;
	}
}
