package com.tomatolive.common.api;

import java.util.Map;
import java.util.stream.Collectors;

import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiExceptionHandler {

	private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionHandler.class);

	@ExceptionHandler(ApiException.class)
	public ResponseEntity<ApiErrorResponse> handleApiException(ApiException exception) {
		return ResponseEntity.status(exception.getStatus()).body(ApiErrorResponse.of(
				exception.getCode(), exception.getMessage(), exception.getDetails()));
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException exception) {
		Map<String, Object> fields = exception.getBindingResult().getFieldErrors().stream()
				.collect(Collectors.toMap(FieldError::getField, error -> error.getDefaultMessage() == null
						? "Invalid value" : error.getDefaultMessage(), (first, ignored) -> first));
		return ResponseEntity.badRequest().body(ApiErrorResponse.of(
				"validation_error", "Request validation failed", Map.of("fields", fields)));
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ApiErrorResponse> handleConstraintViolation(ConstraintViolationException exception) {
		Map<String, Object> fields = exception.getConstraintViolations().stream()
				.collect(Collectors.toMap(violation -> violation.getPropertyPath().toString(),
						violation -> violation.getMessage(), (first, ignored) -> first));
		return ResponseEntity.badRequest().body(ApiErrorResponse.of(
				"validation_error", "Request validation failed", Map.of("fields", fields)));
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ApiErrorResponse> handleUnreadableRequest(HttpMessageNotReadableException exception) {
		return ResponseEntity.badRequest().body(ApiErrorResponse.of("invalid_request", "Request body is invalid"));
	}

	@ExceptionHandler(DataIntegrityViolationException.class)
	public ResponseEntity<ApiErrorResponse> handleDataConflict(DataIntegrityViolationException exception) {
		return ResponseEntity.status(HttpStatus.CONFLICT)
				.body(ApiErrorResponse.of("conflict", "The request conflicts with existing data"));
	}

	@ExceptionHandler(AuthenticationException.class)
	public ResponseEntity<ApiErrorResponse> handleAuthentication(AuthenticationException exception) {
		return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
				.body(ApiErrorResponse.of("unauthorized", "Authentication failed"));
	}

	@ExceptionHandler(AccessDeniedException.class)
	public ResponseEntity<ApiErrorResponse> handleAccessDenied(AccessDeniedException exception) {
		return ResponseEntity.status(HttpStatus.FORBIDDEN)
				.body(ApiErrorResponse.of("forbidden", "Access is denied"));
	}

	@ExceptionHandler(ResponseStatusException.class)
	public ResponseEntity<ApiErrorResponse> handleResponseStatus(ResponseStatusException exception) {
		HttpStatus status = HttpStatus.resolve(exception.getStatusCode().value());
		if (status == null) {
			status = HttpStatus.INTERNAL_SERVER_ERROR;
		}
		String code = status == HttpStatus.NOT_FOUND ? "not_found" : "request_failed";
		String message = status.is4xxClientError() ? "The request could not be completed" : "An unexpected error occurred";
		return ResponseEntity.status(status).body(ApiErrorResponse.of(code, message));
	}

	@ExceptionHandler(ErrorResponseException.class)
	public ResponseEntity<ApiErrorResponse> handleFrameworkError(ErrorResponseException exception) {
		HttpStatus status = HttpStatus.resolve(exception.getStatusCode().value());
		if (status == null) {
			status = HttpStatus.INTERNAL_SERVER_ERROR;
		}
		String code = status == HttpStatus.NOT_FOUND ? "not_found" : "request_failed";
		String message = status == HttpStatus.NOT_FOUND
				? "Resource not found" : "The request could not be completed";
		return ResponseEntity.status(status).body(ApiErrorResponse.of(code, message));
	}

	@ExceptionHandler(NoResourceFoundException.class)
	public ResponseEntity<ApiErrorResponse> handleMissingResource(NoResourceFoundException exception) {
		return ResponseEntity.status(HttpStatus.NOT_FOUND)
				.body(ApiErrorResponse.of("not_found", "Resource not found"));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception exception) {
		LOGGER.error("Unhandled request error: {}", exception.getClass().getName());
		return ResponseEntity.internalServerError()
				.body(ApiErrorResponse.of("internal_error", "An unexpected error occurred"));
	}
}
