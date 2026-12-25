package com.tomato.live.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";

    @Bean
    OpenAPI tomatoLiveOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Tomato Live API")
                        .version("1.0.0")
                        .description("Order lifecycle, dispatch, payments, and support. Protected routes use "
                                + "Bearer JWT and enforce participant ownership. API errors use "
                                + "{error:{code,message,request_id}}; common status codes are 400, 401, 403, "
                                + "404, 409, and 429. Tracking uses text/event-stream: "
                                + "snapshot on connect, then status/location/eta/delay events with persisted "
                                + "event IDs. Send Last-Event-ID to replay later events; heartbeat comments "
                                + "are sent every 15 seconds. ETA is an estimate."))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT"))
                        .addSchemas("ApiErrorResponse", new ObjectSchema().addProperty("error",
                                new ObjectSchema().addProperty("code", new StringSchema())
                                        .addProperty("message", new StringSchema())
                                        .addProperty("request_id", new StringSchema())
                                        .required(List.of("code", "message", "request_id")))
                                .required(List.of("error")))
                        .addSchemas("TrackingEvent", new ObjectSchema()
                                .addProperty("id", new StringSchema().description("SSE event ID; use as Last-Event-ID on reconnect"))
                                .addProperty("event", new StringSchema().description("status, location, eta, or delay"))
                                .addProperty("data", new ObjectSchema())));
    }

    @Bean
    OpenApiCustomizer standardErrorResponses() {
        return openApi -> {
            if (openApi.getComponents() == null) {
                openApi.setComponents(new Components());
            }
            openApi.getComponents().addSchemas("ApiErrorResponse", new ObjectSchema()
                    .addProperty("error", new ObjectSchema()
                            .addProperty("code", new StringSchema())
                            .addProperty("message", new StringSchema())
                            .addProperty("request_id", new StringSchema())
                            .required(List.of("code", "message", "request_id")))
                    .required(List.of("error")));
            openApi.getPaths().forEach((path, pathItem) ->
                    pathItem.readOperationsMap().forEach((method, operation) -> {
                    addError(operation, "400", "Invalid request or parameter.");
                    if (operation.getSecurity() != null && !operation.getSecurity().isEmpty()) {
                        addError(operation, "401", "A valid bearer token is required.");
                        addError(operation, "403", "The caller is not allowed to access this resource.");
                    }
                    if (path.startsWith("/api/orders") || path.startsWith("/api/riders")
                            || path.startsWith("/api/support")) {
                        addError(operation, "404", "The requested order, rider, or resource was not found.");
                        addError(operation, "409", "The request conflicts with the current resource state.");
                    }
                    if (path.startsWith("/api/")) {
                        addError(operation, "429", "The request rate limit was exceeded.");
                    }
                    addError(operation, "500", "An unexpected server error occurred.");
                    }));
        };
    }

    private void addError(io.swagger.v3.oas.models.Operation operation, String status, String description) {
        operation.getResponses().addApiResponse(status, new ApiResponse()
                .description(description)
                .content(new Content().addMediaType("application/json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/ApiErrorResponse")))));
    }
}
