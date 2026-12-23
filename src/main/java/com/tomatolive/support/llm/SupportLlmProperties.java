package com.tomatolive.support.llm;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SupportLlmProperties {

	private final String apiKey;
	private final String model;
	private final String fallbackModel;
	private final int timeoutSeconds;

	public SupportLlmProperties(
			@Value("${app.support.gemini-api-key:}") String apiKey,
			@Value("${app.support.gemini-model:gemini-2.5-flash}") String model,
			@Value("${app.support.gemini-model-fallback:}") String fallbackModel,
			@Value("${app.support.llm-timeout-seconds:20}") int timeoutSeconds) {
		this.apiKey = apiKey;
		this.model = model;
		this.fallbackModel = fallbackModel;
		this.timeoutSeconds = timeoutSeconds;
	}

	public String apiKey() {
		return apiKey;
	}

	public String model() {
		return model;
	}

	public String fallbackModel() {
		return fallbackModel;
	}

	public int timeoutSeconds() {
		return timeoutSeconds;
	}

	public boolean configured() {
		return !apiKey.isBlank() && !apiKey.startsWith("REPLACE_WITH_");
	}
}
