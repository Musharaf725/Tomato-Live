package com.tomatolive.support.llm;

import java.util.List;

import tools.jackson.databind.JsonNode;

public interface LlmClient {

	GenerateContentResult generate(String model, List<JsonNode> contents, boolean toolsEnabled);

	record GenerateContentResult(JsonNode candidateContent, List<FunctionCall> functionCalls, String text) {
		public GenerateContentResult {
			functionCalls = List.copyOf(functionCalls);
		}
	}

	record FunctionCall(String name, JsonNode arguments, String id) {
	}
}
