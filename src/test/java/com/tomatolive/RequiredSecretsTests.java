package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.tomatolive.auth.service.RequiredSecrets;

class RequiredSecretsTests {

	@Test
	void requiresJwtSecret() {
		IllegalStateException exception = assertThrows(
				IllegalStateException.class, () -> new RequiredSecrets("", "webhook"));
		assertEquals("JWT_SECRET is required", exception.getMessage());
	}

	@Test
	void requiresAtLeast32JwtSecretCharacters() {
		IllegalStateException exception = assertThrows(
				IllegalStateException.class, () -> new RequiredSecrets("short", "webhook"));
		assertEquals("JWT_SECRET must contain at least 32 characters for HS256", exception.getMessage());
	}

	@Test
	void requiresWebhookSecret() {
		IllegalStateException exception = assertThrows(
				IllegalStateException.class, () -> new RequiredSecrets("a".repeat(32), ""));
		assertEquals("WEBHOOK_SECRET is required", exception.getMessage());
	}
}
