package com.tomatolive.common.api;

import java.util.List;
import java.util.Map;

import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.tags.Tag;

@Configuration
public class OpenApiConfiguration {

	@Bean
	OpenAPI tomatoLiveOpenApi() {
		ObjectSchema errorBody = new ObjectSchema();
		errorBody.addProperty("code", new StringSchema());
		errorBody.addProperty("message", new StringSchema());
		errorBody.addProperty("details", new ObjectSchema());
		ObjectSchema errorEnvelope = new ObjectSchema();
		errorEnvelope.addProperty("error", errorBody);

		return new OpenAPI()
				.info(new Info()
						.title("Tomato Live API")
						.description("Order placement, payment, dispatch, rider tracking, and customer support API.")
						.version("1.0.0"))
				.tags(List.of(
						new Tag().name("Auth").description("Registration, login, and identity"),
						new Tag().name("Orders").description("Order creation, state changes, and order details"),
						new Tag().name("Riders").description("Rider location updates"),
						new Tag().name("Dispatch").description("Rider offer polling and responses"),
						new Tag().name("Tracking").description("Live server-sent order tracking"),
						new Tag().name("Payments").description("Signed payment-provider webhooks"),
						new Tag().name("Support").description("Customer support and operational delay reports"),
						new Tag().name("Eval").description("Test-only actor setup hooks")))
				.components(new Components()
						.addSecuritySchemes("bearerAuth", new SecurityScheme()
								.type(SecurityScheme.Type.HTTP)
								.scheme("bearer")
								.bearerFormat("JWT")
								.description("Stateless HS256 JWT. Send as Authorization: Bearer <token>."))
						.addSchemas("ApiErrorResponse", errorEnvelope));
	}

	@Bean
	OperationCustomizer standardErrorResponses() {
		return (operation, handlerMethod) -> {
			if (operation.getResponses() == null) {
				operation.responses(new ApiResponses());
			}
			operation.getResponses().putIfAbsent("400",
					errorResponse("Invalid request. Codes include validation_error, invalid_request, and endpoint-specific input errors.",
							"validation_error", "Request validation failed"));
			operation.getResponses().putIfAbsent("401",
					errorResponse("Authentication or signature validation failed (for example unauthorized, invalid_credentials, or INVALID_SIGNATURE).",
							"unauthorized", "Authentication is required"));
			operation.getResponses().putIfAbsent("403",
					errorResponse("The authenticated caller does not have the required role or ownership.",
							"forbidden", "Access is denied"));
			operation.getResponses().putIfAbsent("404",
					errorResponse("The requested resource was not found (for example ORDER_NOT_FOUND or OFFER_NOT_FOUND).",
							"not_found", "Resource not found"));
			operation.getResponses().putIfAbsent("409",
					errorResponse("The request conflicts with current state (for example PAYMENT_REQUIRED, ILLEGAL_TRANSITION, OFFER_EXPIRED, or OFFER_NOT_PENDING).",
							"ILLEGAL_TRANSITION", "The requested state transition is not allowed"));
			operation.getResponses().putIfAbsent("422",
					errorResponse("The request is valid but cannot be processed (for example IDEMPOTENCY_KEY_REUSED or PAYMENT_AMOUNT_MISMATCH).",
							"IDEMPOTENCY_KEY_REUSED", "Idempotency key was already used with a different request"));
			return operation;
		};
	}

	private ApiResponse errorResponse(String description, String code, String message) {
		return new ApiResponse()
				.description(description)
				.content(new Content().addMediaType("application/json", new MediaType()
						.schema(new Schema<>().$ref("#/components/schemas/ApiErrorResponse"))
						.addExamples("standard", new Example().value(Map.of("error", Map.of(
								"code", code,
								"message", message,
								"details", Map.of()))))));
	}
}
