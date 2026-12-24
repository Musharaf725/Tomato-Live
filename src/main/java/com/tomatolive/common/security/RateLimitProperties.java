package com.tomatolive.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(
		boolean enabled,
		int authPerMinute,
		int ordersPerMinute,
		int riderLocationPerMinute,
		int riderLocationBurst,
		int supportPerMinute,
		int defaultPerMinute) {

	public RateLimitProperties {
		if (authPerMinute < 1 || ordersPerMinute < 1 || riderLocationPerMinute < 1
				|| riderLocationBurst < 1 || supportPerMinute < 1 || defaultPerMinute < 1) {
			throw new IllegalArgumentException("Rate limits and burst capacity must be positive");
		}
	}
}
