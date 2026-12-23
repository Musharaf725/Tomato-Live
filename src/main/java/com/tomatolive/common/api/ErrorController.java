package com.tomatolive.common.api;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "Orders")
public class ErrorController implements org.springframework.boot.webmvc.error.ErrorController {

	@RequestMapping("/error")
	@Operation(summary = "Format framework errors",
			description = "Framework error dispatch endpoint. Converts servlet routing errors into the standard API error envelope; normally invoked internally.",
			security = {})
	@ApiResponse(responseCode = "4XX", description = "Standard error envelope")
	public ResponseEntity<ApiErrorResponse> handleError(HttpServletRequest request) {
		Object statusAttribute = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
		int statusCode = statusAttribute instanceof Integer code ? code : HttpStatus.INTERNAL_SERVER_ERROR.value();
		HttpStatus status = HttpStatus.resolve(statusCode);
		if (status == null) {
			status = HttpStatus.INTERNAL_SERVER_ERROR;
		}
		String code = switch (status) {
			case NOT_FOUND -> "not_found";
			case UNAUTHORIZED -> "unauthorized";
			case FORBIDDEN -> "forbidden";
			default -> "request_failed";
		};
		String message = switch (status) {
			case NOT_FOUND -> "Resource not found";
			case UNAUTHORIZED -> "Authentication is required";
			case FORBIDDEN -> "Access is denied";
			default -> "The request could not be completed";
		};
		return ResponseEntity.status(status).body(ApiErrorResponse.of(code, message));
	}
}
