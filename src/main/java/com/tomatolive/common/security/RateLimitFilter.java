package com.tomatolive.common.security;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import tools.jackson.databind.ObjectMapper;

import com.tomatolive.common.api.ApiErrorResponse;

public class RateLimitFilter extends OncePerRequestFilter {

	private static final Pattern RIDER_LOCATION_PATH = Pattern.compile("^/api/riders/([^/]+)/location$");
	private static final long BUCKET_IDLE_NANOS = TimeUnit.MINUTES.toNanos(15);
	private static final long CLEANUP_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);
	private static final String UNKNOWN_USER = "unknown";

	private final RateLimitProperties properties;
	private final ObjectMapper objectMapper;
	private final LongSupplier nanoTime;
	private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();
	private final AtomicLong lastCleanupNanos;

	public RateLimitFilter(RateLimitProperties properties, ObjectMapper objectMapper) {
		this(properties, objectMapper, System::nanoTime);
	}

	RateLimitFilter(RateLimitProperties properties, ObjectMapper objectMapper, LongSupplier nanoTime) {
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.nanoTime = nanoTime;
		this.lastCleanupNanos = new AtomicLong(nanoTime.getAsLong());
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {
		if (!properties.enabled()) {
			filterChain.doFilter(request, response);
			return;
		}

		long now = nanoTime.getAsLong();
		evictIdleBuckets(now);
		RateLimitRule rule = rateLimitRule(request);
		if (rule == null) {
			filterChain.doFilter(request, response);
			return;
		}

		Decision decision = consume(rule, now);
		response.setHeader("X-RateLimit-Limit", Integer.toString(rule.limit()));
		response.setHeader("X-RateLimit-Remaining", Integer.toString(decision.remaining()));
		if (!decision.allowed()) {
			response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
			response.setHeader("Retry-After", Integer.toString(decision.retryAfterSeconds()));
			response.setContentType(MediaType.APPLICATION_JSON_VALUE);
			objectMapper.writeValue(response.getOutputStream(),
					ApiErrorResponse.of("RATE_LIMITED", "Request rate limit exceeded"));
			return;
		}

		filterChain.doFilter(request, response);
	}

	private RateLimitRule rateLimitRule(HttpServletRequest request) {
		String path = request.getServletPath();
		String method = request.getMethod();
		if (isExempt(method, path)) {
			return null;
		}

		if ("POST".equals(method)
				&& ("/api/auth/login".equals(path) || "/api/auth/register".equals(path))) {
			String remoteAddress = request.getRemoteAddr();
			String ip = remoteAddress == null || remoteAddress.isBlank() ? UNKNOWN_USER : remoteAddress;
			return new RateLimitRule("auth-ip:" + ip, properties.authPerMinute(), properties.authPerMinute());
		}

		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !authentication.isAuthenticated()
				|| authentication instanceof AnonymousAuthenticationToken) {
			return null;
		}
		String userId = authenticatedUserId(authentication);
		if ("POST".equals(method) && "/api/orders".equals(path)) {
			return new RateLimitRule("orders-user:" + userId,
					properties.ordersPerMinute(), properties.ordersPerMinute());
		}
		if ("POST".equals(method) && "/api/support/ask".equals(path)) {
			return new RateLimitRule("support-user:" + userId,
					properties.supportPerMinute(), properties.supportPerMinute());
		}

		Matcher riderLocation = RIDER_LOCATION_PATH.matcher(path);
		if ("POST".equals(method) && riderLocation.matches()) {
			return new RateLimitRule("rider-location:" + riderLocation.group(1),
					properties.riderLocationPerMinute(), properties.riderLocationBurst());
		}
		return new RateLimitRule("authenticated-user:" + userId,
				properties.defaultPerMinute(), properties.defaultPerMinute());
	}

	private boolean isExempt(String method, String path) {
		return "/api/payments/webhook".equals(path)
				|| "/api/eval".equals(path)
				|| path.startsWith("/api/eval/")
				|| "/actuator".equals(path)
				|| path.startsWith("/actuator/")
				|| "/docs".equals(path)
				|| path.startsWith("/docs/")
				|| "/swagger-ui".equals(path)
				|| path.startsWith("/swagger-ui/")
				|| "/v3/api-docs".equals(path)
				|| path.startsWith("/v3/api-docs/")
				|| ("GET".equals(method) && path.matches("/api/orders/[^/]+/track"));
	}

	private String authenticatedUserId(Authentication authentication) {
		if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
			String subject = jwtAuthentication.getToken().getSubject();
			if (subject != null && !subject.isBlank()) {
				return subject;
			}
		}
		String name = authentication.getName();
		return name == null || name.isBlank() ? UNKNOWN_USER : name;
	}

	private Decision consume(RateLimitRule rule, long now) {
		while (true) {
			TokenBucket bucket = buckets.computeIfAbsent(rule.key(),
					ignored -> new TokenBucket(rule.capacity(), now));
			Decision decision = bucket.tryConsume(rule.limit(), rule.capacity(), now);
			if (decision != null) {
				return decision;
			}
			buckets.remove(rule.key(), bucket);
		}
	}

	private void evictIdleBuckets(long now) {
		long previousCleanup = lastCleanupNanos.get();
		if (now - previousCleanup < CLEANUP_INTERVAL_NANOS
				|| !lastCleanupNanos.compareAndSet(previousCleanup, now)) {
			return;
		}
		buckets.forEach((key, bucket) -> {
			if (bucket.markEvictedIfIdle(now, BUCKET_IDLE_NANOS)) {
				buckets.remove(key, bucket);
			}
		});
	}

	int bucketCount() {
		return buckets.size();
	}

	private record RateLimitRule(String key, int limit, int capacity) {
	}

	private record Decision(boolean allowed, int remaining, int retryAfterSeconds) {
	}

	private record BucketState(double tokens, long refilledAtNanos, long lastAccessNanos, boolean evicted) {
	}

	private static final class TokenBucket {

		private final AtomicReference<BucketState> state;

		private TokenBucket(int capacity, long now) {
			state = new AtomicReference<>(new BucketState(capacity, now, now, false));
		}

		private Decision tryConsume(int limit, int capacity, long now) {
			double tokensPerNanosecond = limit / 60_000_000_000.0;
			while (true) {
				BucketState current = state.get();
				if (current.evicted()) {
					return null;
				}
				long elapsed = Math.max(0L, now - current.refilledAtNanos());
				double available = Math.min(capacity, current.tokens() + elapsed * tokensPerNanosecond);
				boolean allowed = available >= 1.0;
				double remainingTokens = allowed ? available - 1.0 : available;
				BucketState updated = new BucketState(remainingTokens, now, now, false);
				if (state.compareAndSet(current, updated)) {
					int remaining = Math.max(0, (int) Math.floor(remainingTokens));
					int retryAfter = allowed ? 0
							: Math.max(1, (int) Math.ceil((1.0 - available) * 60.0 / limit));
					return new Decision(allowed, remaining, retryAfter);
				}
			}
		}

		private boolean markEvictedIfIdle(long now, long idleNanos) {
			while (true) {
				BucketState current = state.get();
				if (current.evicted()) {
					return true;
				}
				if (now - current.lastAccessNanos() < idleNanos) {
					return false;
				}
				BucketState evicted = new BucketState(current.tokens(), current.refilledAtNanos(),
						current.lastAccessNanos(), true);
				if (state.compareAndSet(current, evicted)) {
					return true;
				}
			}
		}
	}
}
