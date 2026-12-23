package com.tomatolive.support.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.tomatolive.common.api.ApiException;
import com.tomatolive.support.domain.DelayReason;
import com.tomatolive.support.api.SupportAskRequest;
import com.tomatolive.support.api.SupportAskResponse;
import com.tomatolive.support.api.SupportAskResponse.Source;
import com.tomatolive.support.llm.LlmClient;
import com.tomatolive.support.llm.LlmClientException;
import com.tomatolive.support.llm.SupportLlmProperties;
import com.tomatolive.support.repo.SupportRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Service
public class SupportAssistantService {

	private static final int MAX_TOOL_ROUNDS = 4;
	private static final Pattern NUMERIC_CLAIM = Pattern.compile("\\b\\d+\\b");

	private final SupportToolService tools;
	private final LlmClient llmClient;
	private final SupportLlmProperties llmProperties;
	private final ObjectMapper objectMapper;

	public SupportAssistantService(
			SupportToolService tools,
			LlmClient llmClient,
			SupportLlmProperties llmProperties,
			ObjectMapper objectMapper) {
		this.tools = tools;
		this.llmClient = llmClient;
		this.llmProperties = llmProperties;
		this.objectMapper = objectMapper;
	}

	public SupportAskResponse ask(SupportAskRequest request, SupportToolService.Caller caller) {
		UUID orderId = request.orderId();
		CollectedResults collected = new CollectedResults();
		if (orderId == null) {
			SupportToolService.ToolOutput recent = tools.invoke(
					"list_my_recent_orders", null, null, caller);
			collected.add("list_my_recent_orders", recent);
			orderId = tools.mostRecentActiveOrder(caller);
			if (orderId == null) {
				return response(
						"There is no active order to look up.", null, collected, "fallback");
			}
		} else if (tools.orderExists(orderId) && !tools.visibleOrderExists(orderId, caller)) {
			throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found");
		} else if (!tools.orderExists(orderId)) {
			return response(
					"I don't have information about that order.", orderId, collected, "fallback");
		}

		if (!llmProperties.configured()) {
			return fallback(request.question(), orderId, caller, collected);
		}

		try {
			String answer = runToolLoop(request.question(), orderId, caller, collected, llmProperties.model());
			if (answer != null && !answer.isBlank() && collected.grounded
					&& collected.containsOnlyToolBackedClaims(answer)) {
				return response(answer, orderId, collected, "llm");
			}
		} catch (LlmClientException exception) {
			String fallbackModel = llmProperties.fallbackModel();
			if (isRetryableModelFailure(exception.getStatusCode()) && !fallbackModel.isBlank()) {
				try {
					String answer = runToolLoop(request.question(), orderId, caller, collected, fallbackModel);
					if (answer != null && !answer.isBlank() && collected.grounded
							&& collected.containsOnlyToolBackedClaims(answer)) {
						return response(answer, orderId, collected, "llm");
					}
				} catch (LlmClientException ignored) {
					return fallback(request.question(), orderId, caller, collected);
				}
			}
		}
		return fallback(request.question(), orderId, caller, collected);
	}

	private String runToolLoop(
			String question,
			UUID orderId,
			SupportToolService.Caller caller,
			CollectedResults collected,
			String model) {
		List<JsonNode> contents = new ArrayList<>();
		ObjectNode userContent = objectMapper.createObjectNode();
		userContent.put("role", "user");
		userContent.putArray("parts").addObject().put("text", question);
		contents.add(userContent);

		for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
			LlmClient.GenerateContentResult result = callModel(model, contents, true);
			if (result.functionCalls().isEmpty()) {
				return result.text();
			}
			if (result.candidateContent() == null) {
				return null;
			}
			contents.add(result.candidateContent());
			ObjectNode functionResponses = objectMapper.createObjectNode();
			functionResponses.put("role", "user");
			ArrayNode parts = functionResponses.putArray("parts");
			for (LlmClient.FunctionCall functionCall : result.functionCalls()) {
				UUID requestedOrderId = readOrderId(functionCall.arguments());
				SupportToolService.ToolOutput toolOutput = tools.invoke(
						functionCall.name(), requestedOrderId, orderId, caller);
				collected.add(functionCall.name(), toolOutput);
				ObjectNode responsePart = parts.addObject().putObject("functionResponse");
				responsePart.put("name", functionCall.name());
				if (functionCall.id() != null && !functionCall.id().isBlank()) {
					responsePart.put("id", functionCall.id());
				}
				responsePart.set("response", objectMapper.createObjectNode()
						.set("result", objectMapper.valueToTree(toolOutput.data())));
			}
			contents.add(functionResponses);
		}

		return callModel(model, contents, false).text();
	}

	private LlmClient.GenerateContentResult callModel(
			String model, List<JsonNode> contents, boolean toolsEnabled) {
		try {
			return llmClient.generate(model, List.copyOf(contents), toolsEnabled);
		} catch (LlmClientException exception) {
			throw exception;
		} catch (RuntimeException exception) {
			throw new LlmClientException(0, exception);
		}
	}

	private UUID readOrderId(JsonNode arguments) {
		if (arguments == null || !arguments.path("order_id").isTextual()) {
			return null;
		}
		try {
			return UUID.fromString(arguments.path("order_id").asString());
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	private SupportAskResponse fallback(
			String question,
			UUID orderId,
			SupportToolService.Caller caller,
			CollectedResults collected) {
		String intentText = question.toLowerCase(Locale.ROOT);
		boolean delayQuestion = containsAny(intentText, "late", "why", "delay", "slow");
		boolean trackingQuestion = containsAny(intentText, "where", "status", "track");
		if (!delayQuestion && !trackingQuestion) {
			return response(
					"I can help with an order's status, location, or delay. I don't have other information.",
					orderId, collected, "fallback");
		}

		if (delayQuestion) {
			collected.add("get_order_status",
					tools.invoke("get_order_status", orderId, orderId, caller));
			collected.add("get_rider_tracking",
					tools.invoke("get_rider_tracking", orderId, orderId, caller));
			collected.add("get_dispatch_history",
					tools.invoke("get_dispatch_history", orderId, orderId, caller));
			DelayReasonAndEvidence delay = collected.delayReason();
			if (delay.reason() == null) {
				return response("I don't have information about why this order is delayed.",
						orderId, collected, "fallback");
			}
			return response(delay.evidence(), orderId, collected, "fallback", delay.reason());
		}

		SupportToolService.ToolOutput status = tools.invoke("get_order_status", orderId, orderId, caller);
		collected.add("get_order_status", status);
		if (!status.hasData()) {
			return response("I don't have information about that order.", orderId, collected, "fallback");
		}
		SupportToolService.OrderStatusResult order =
				(SupportToolService.OrderStatusResult) status.data();
		SupportToolService.ToolOutput tracking = tools.invoke(
				"get_rider_tracking", orderId, orderId, caller);
		collected.add("get_rider_tracking", tracking);
		SupportToolService.RiderTrackingResult rider = tracking.hasData()
				? (SupportToolService.RiderTrackingResult) tracking.data() : null;
		String answer = "Your order is " + order.status() + ". "
				+ (rider == null || rider.etaSeconds() == null
						? "I don't have a current ETA."
						: "The current ETA is " + rider.etaSeconds() + " seconds.");
		return response(answer, orderId, collected, "fallback", status.delayReason());
	}

	private boolean containsAny(String question, String... words) {
		for (String word : words) {
			if (question.contains(word)) {
				return true;
			}
		}
		return false;
	}

	private boolean isRetryableModelFailure(int statusCode) {
		return statusCode == 429 || statusCode >= 500 && statusCode <= 599;
	}

	private SupportAskResponse response(
			String answer, UUID orderId, CollectedResults collected, String mode) {
		return response(answer, orderId, collected, mode, collected.delayReason().reason());
	}

	private SupportAskResponse response(
			String answer,
			UUID orderId,
			CollectedResults collected,
			String mode,
			DelayReason delayReason) {
		return new SupportAskResponse(answer, orderId, collected.grounded,
				delayReason, List.copyOf(collected.sources), mode);
	}

	private static final class CollectedResults {
		private final Set<Source> sources = new LinkedHashSet<>();
		private final Set<String> statuses = new LinkedHashSet<>();
		private final Set<String> numericFacts = new LinkedHashSet<>();
		private boolean grounded;
		private DelayReason reason;
		private String evidence;

		private void add(String tool, SupportToolService.ToolOutput output) {
			grounded |= output.hasData();
			output.sourceOrderIds().forEach(orderId -> sources.add(new Source(tool, orderId)));
			if (output.delayReason() != null && output.delayReason() != DelayReason.NOT_DELAYED) {
				reason = output.delayReason();
			} else if (reason == null && output.delayReason() != null) {
				reason = output.delayReason();
			}
			if (output.data() instanceof SupportToolService.OrderStatusResult status) {
				evidence = status.delayEvidence();
				statuses.add(status.status());
				numericFacts.add(status.total().stripTrailingZeros().toPlainString());
			} else if (output.data() instanceof SupportToolService.RiderTrackingResult tracking) {
				evidence = tracking.delayEvidence();
				if (tracking.etaSeconds() != null) {
					numericFacts.add(tracking.etaSeconds().toString());
				}
				if (tracking.locationAgeSeconds() != null) {
					numericFacts.add(tracking.locationAgeSeconds().toString());
				}
			} else if (output.data() instanceof SupportToolService.DispatchHistoryResult dispatch) {
				evidence = dispatch.delayEvidence();
				numericFacts.add(Long.toString(dispatch.expiredCount()));
				numericFacts.add(Long.toString(dispatch.rejectedCount()));
				numericFacts.add(Long.toString(dispatch.secondsSinceReady()));
			} else if (output.data() instanceof List<?> results) {
				for (Object item : results) {
					if (item instanceof SupportRepository.RecentOrder recent) {
						statuses.add(recent.status());
					}
				}
			}
		}

		private DelayReasonAndEvidence delayReason() {
			return new DelayReasonAndEvidence(reason, evidence);
		}

		private boolean containsOnlyToolBackedClaims(String answer) {
			String upper = answer.toUpperCase(Locale.ROOT);
			for (String status : List.of(
					"PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED")) {
				if (upper.matches("(?s).*\\b" + status + "\\b.*") && !statuses.contains(status)) {
					return false;
				}
			}
			Matcher matcher = NUMERIC_CLAIM.matcher(answer);
			while (matcher.find()) {
				if (!numericFacts.contains(matcher.group())) {
					return false;
				}
			}
			return true;
		}
	}

	private record DelayReasonAndEvidence(DelayReason reason, String evidence) {
	}
}
