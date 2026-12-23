package com.tomatolive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.tomatolive.support.api.SupportAskRequest;
import com.tomatolive.support.domain.DelayReason;
import com.tomatolive.support.llm.LlmClient;
import com.tomatolive.support.llm.LlmClientException;
import com.tomatolive.support.llm.SupportLlmProperties;
import com.tomatolive.support.service.SupportAssistantService;
import com.tomatolive.support.service.SupportToolService;

import tools.jackson.databind.ObjectMapper;

class SupportAssistantFallbackTests {

	private final UUID orderId = UUID.randomUUID();
	private final SupportToolService.Caller caller =
			new SupportToolService.Caller(UUID.randomUUID(), List.of("CUSTOMER"));
	private final SupportToolService tools = mock(SupportToolService.class);

	@Test
	void missingApiKeyUsesTheDatabaseToolFallback() {
		SupportAssistantService assistant = assistant("", (model, contents, enabled) -> {
			throw new AssertionError("LLM must not be called without a configured key");
		});
		stubOwnedOrder();

		var response = assistant.ask(new SupportAskRequest("where is my order?", orderId), caller);

		assertEquals("fallback", response.mode());
		assertTrue(response.answer().contains("READY"));
		assertTrue(response.answer().contains("240 seconds"));
		assertTrue(response.grounded());
	}

	@Test
	void thrownLlmClientFailureUsesTheSameDeterministicFallback() {
		SupportAssistantService assistant = assistant("test-key",
				(model, contents, enabled) -> {
					throw new IllegalStateException("fake network failure");
				});
		stubOwnedOrder();

		var response = assistant.ask(new SupportAskRequest("track my order", orderId), caller);

		assertEquals("fallback", response.mode());
		assertTrue(response.answer().contains("READY"));
		assertTrue(response.answer().contains("240 seconds"));
	}

	private SupportAssistantService assistant(String apiKey, LlmClient llmClient) {
		return new SupportAssistantService(
				tools,
				llmClient,
				new SupportLlmProperties(apiKey, "test-model", "", 1),
				new ObjectMapper());
	}

	private void stubOwnedOrder() {
		when(tools.orderExists(orderId)).thenReturn(true);
		when(tools.visibleOrderExists(orderId, caller)).thenReturn(true);
		SupportToolService.OrderStatusResult status = new SupportToolService.OrderStatusResult(
				orderId, "READY", "PAID", new BigDecimal("12.00"), Instant.now(), Instant.now(),
				List.of(), DelayReason.NOT_DELAYED, "No configured delay threshold has been exceeded.");
		SupportToolService.RiderTrackingResult tracking = new SupportToolService.RiderTrackingResult(
				orderId, true, UUID.randomUUID(), 1.0, 1.0, 10L, true, 240,
				DelayReason.NOT_DELAYED, "The delivery is within the promised time.");
		when(tools.invoke(eq("get_order_status"), eq(orderId), eq(orderId), eq(caller)))
				.thenReturn(new SupportToolService.ToolOutput(status, true, List.of(orderId), DelayReason.NOT_DELAYED));
		when(tools.invoke(eq("get_rider_tracking"), eq(orderId), eq(orderId), eq(caller)))
				.thenReturn(new SupportToolService.ToolOutput(
						tracking, true, List.of(orderId), DelayReason.NOT_DELAYED));
		when(tools.invoke(eq("get_dispatch_history"), eq(orderId), eq(orderId), eq(caller)))
				.thenReturn(new SupportToolService.ToolOutput(
						new SupportToolService.DispatchHistoryResult(
								orderId, List.of(), 0, 0, 0, DelayReason.NOT_DELAYED, "No delay."),
						true, List.of(orderId), DelayReason.NOT_DELAYED));
	}
}
