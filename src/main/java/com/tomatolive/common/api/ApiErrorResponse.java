package com.tomatolive.common.api;

import java.util.Map;

public record ApiErrorResponse(ErrorBody error) {

	public static ApiErrorResponse of(String code, String message) {
		return of(code, message, Map.of());
	}

	public static ApiErrorResponse of(String code, String message, Map<String, Object> details) {
		return new ApiErrorResponse(new ErrorBody(code, message, details));
	}

	public record ErrorBody(String code, String message, Map<String, Object> details) {
	}
}
