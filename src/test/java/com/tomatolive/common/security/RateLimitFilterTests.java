package com.tomatolive.common.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class RateLimitFilterTests {

	private static final String USER_ID = "8d24de67-8fb0-4b54-a465-b2337a117a53";

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void blockedRequestUsesStandardErrorAndRateLimitHeaders() throws Exception {
		AtomicLong ticker = new AtomicLong();
		RateLimitFilter filter = filter(properties(true, 2, 2, 120, 10, 2, 2), ticker);

		MockHttpServletResponse first = send(filter, "POST", "/api/orders", USER_ID, "192.0.2.1", null);
		MockHttpServletResponse second = send(filter, "POST", "/api/orders", USER_ID, "192.0.2.1", null);
		MockHttpServletResponse blocked = send(filter, "POST", "/api/orders", USER_ID, "192.0.2.1", null);

		assertEquals(204, first.getStatus());
		assertEquals("2", first.getHeader("X-RateLimit-Limit"));
		assertEquals("1", first.getHeader("X-RateLimit-Remaining"));
		assertEquals(204, second.getStatus());
		assertEquals("0", second.getHeader("X-RateLimit-Remaining"));
		assertEquals(429, blocked.getStatus());
		assertEquals("2", blocked.getHeader("X-RateLimit-Limit"));
		assertEquals("0", blocked.getHeader("X-RateLimit-Remaining"));
		assertEquals("30", blocked.getHeader("Retry-After"));
		assertEquals("application/json", blocked.getContentType());

		JsonNode error = new ObjectMapper().readTree(blocked.getContentAsString()).path("error");
		assertEquals("RATE_LIMITED", error.path("code").asString());
		assertEquals("Request rate limit exceeded", error.path("message").asString());
		assertTrue(error.path("details").isObject());
	}

	@Test
	void oneUsersLimitDoesNotAffectAnotherAndAuthIsKeyedByRemoteAddress() throws Exception {
		AtomicLong ticker = new AtomicLong();
		RateLimitFilter filter = filter(properties(true, 2, 2, 120, 10, 2, 2), ticker);

		send(filter, "POST", "/api/orders", USER_ID, "192.0.2.1", null);
		send(filter, "POST", "/api/orders", USER_ID, "192.0.2.1", null);
		MockHttpServletResponse anotherUser = send(filter, "POST", "/api/orders",
				"c985a6e9-5fbb-444c-9ea9-8f6bb5433e39", "192.0.2.1", null);
		MockHttpServletResponse firstUserAgain = send(filter, "POST", "/api/orders",
				USER_ID, "192.0.2.1", null);

		assertEquals(204, anotherUser.getStatus());
		assertEquals(429, firstUserAgain.getStatus());

		MockHttpServletResponse firstIp = send(filter, "POST", "/api/auth/login", null,
				"198.51.100.10", "203.0.113.1");
		MockHttpServletResponse sameIp = send(filter, "POST", "/api/auth/register", null,
				"198.51.100.10", "203.0.113.2");
		MockHttpServletResponse blockedIp = send(filter, "POST", "/api/auth/login", null,
				"198.51.100.10", "203.0.113.3");
		MockHttpServletResponse anotherIp = send(filter, "POST", "/api/auth/login", null,
				"198.51.100.11", "203.0.113.1");

		assertEquals(204, firstIp.getStatus());
		assertEquals(204, sameIp.getStatus());
		assertEquals(429, blockedIp.getStatus());
		assertEquals(204, anotherIp.getStatus());
	}

	@Test
	void riderLocationBucketsArePerRiderAndFiveSecondPingsAreAllowed() throws Exception {
		AtomicLong ticker = new AtomicLong();
		RateLimitFilter filter = filter(properties(true, 30, 60, 1, 1, 10, 300), ticker);
		String riderOne = "8d24de67-8fb0-4b54-a465-b2337a117a53";
		String riderTwo = "c985a6e9-5fbb-444c-9ea9-8f6bb5433e39";

		assertEquals(204, send(filter, "POST", "/api/riders/" + riderOne + "/location",
				USER_ID, "192.0.2.1", null).getStatus());
		assertEquals(429, send(filter, "POST", "/api/riders/" + riderOne + "/location",
				USER_ID, "192.0.2.1", null).getStatus());
		assertEquals(204, send(filter, "POST", "/api/riders/" + riderTwo + "/location",
				USER_ID, "192.0.2.1", null).getStatus());

		RateLimitFilter pingFilter = filter(properties(true, 30, 60, 120, 10, 10, 300), ticker);
		for (int ping = 0; ping < 100; ping++) {
			ticker.addAndGet(TimeUnit.SECONDS.toNanos(5));
			MockHttpServletResponse response = send(pingFilter, "POST",
					"/api/riders/" + riderOne + "/location", riderOne, "192.0.2.1", null);
			assertEquals(204, response.getStatus(), "Ping " + ping + " was unexpectedly limited");
		}
	}

	@Test
	void webhookEvalHealthDocsAndTrackingAreExempt() throws Exception {
		RateLimitFilter filter = filter(properties(true, 1, 1, 1, 1, 1, 1), new AtomicLong());
		List<String> exemptPaths = List.of(
				"/api/payments/webhook",
				"/api/eval/actors",
				"/actuator/health",
				"/docs",
				"/v3/api-docs",
				"/api/orders/11111111-2222-4333-8444-555555555555/track");

		for (String path : exemptPaths) {
			for (int request = 0; request < 5; request++) {
				String method = path.endsWith("/track") ? "GET" : "POST";
				MockHttpServletResponse response = send(filter, method, path, USER_ID, "192.0.2.1", null);
				assertEquals(204, response.getStatus(), path);
				assertNull(response.getHeader("X-RateLimit-Limit"), path);
			}
		}
	}

	@Test
	void disabledRateLimitingPassesRequestsWithoutCreatingBuckets() throws Exception {
		RateLimitFilter filter = filter(properties(false, 1, 1, 1, 1, 1, 1), new AtomicLong());

		for (int request = 0; request < 5; request++) {
			MockHttpServletResponse response = send(filter, "POST", "/api/orders",
					USER_ID, "192.0.2.1", null);
			assertEquals(204, response.getStatus());
			assertNull(response.getHeader("X-RateLimit-Limit"));
		}

		assertEquals(0, filter.bucketCount());
	}

	@Test
	void idleBucketsAreEvicted() throws Exception {
		AtomicLong ticker = new AtomicLong();
		RateLimitFilter filter = filter(properties(true, 30, 60, 120, 10, 10, 300), ticker);

		send(filter, "GET", "/api/auth/me", USER_ID, "192.0.2.1", null);
		assertEquals(1, filter.bucketCount());

		ticker.addAndGet(TimeUnit.MINUTES.toNanos(16));
		send(filter, "GET", "/api/auth/me", "c985a6e9-5fbb-444c-9ea9-8f6bb5433e39",
				"192.0.2.1", null);

		assertEquals(1, filter.bucketCount());
	}

	private RateLimitFilter filter(RateLimitProperties properties, AtomicLong ticker) {
		return new RateLimitFilter(properties, new ObjectMapper(), ticker::get);
	}

	private RateLimitProperties properties(
			boolean enabled,
			int authPerMinute,
			int ordersPerMinute,
			int riderLocationPerMinute,
			int riderLocationBurst,
			int supportPerMinute,
			int defaultPerMinute) {
		return new RateLimitProperties(enabled, authPerMinute, ordersPerMinute, riderLocationPerMinute,
				riderLocationBurst, supportPerMinute, defaultPerMinute);
	}

	private MockHttpServletResponse send(
			RateLimitFilter filter,
			String method,
			String path,
			String userId,
			String remoteAddress,
			String forwardedFor) throws ServletException, IOException {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		request.setServletPath(path);
		request.setRemoteAddr(remoteAddress);
		if (forwardedFor != null) {
			request.addHeader("X-Forwarded-For", forwardedFor);
		}
		setAuthentication(userId);

		MockHttpServletResponse response = new MockHttpServletResponse();
		filter.doFilter(request, response, (servletRequest, servletResponse) ->
				((HttpServletResponse) servletResponse).setStatus(HttpServletResponse.SC_NO_CONTENT));
		return response;
	}

	private void setAuthentication(String userId) {
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		if (userId != null) {
			Instant issuedAt = Instant.parse("2026-01-01T00:00:00Z");
			Jwt jwt = Jwt.withTokenValue("test-token")
					.header("alg", "HS256")
					.subject(userId)
					.issuedAt(issuedAt)
					.expiresAt(issuedAt.plusSeconds(3600))
					.build();
			context.setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
		}
		SecurityContextHolder.setContext(context);
	}
}
