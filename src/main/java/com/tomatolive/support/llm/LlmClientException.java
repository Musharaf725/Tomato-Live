package com.tomatolive.support.llm;

public class LlmClientException extends RuntimeException {

	private final int statusCode;

	public LlmClientException(int statusCode) {
		super("Gemini request failed");
		this.statusCode = statusCode;
	}

	public LlmClientException(int statusCode, Throwable cause) {
		super("Gemini request failed", cause);
		this.statusCode = statusCode;
	}

	public int getStatusCode() {
		return statusCode;
	}
}
