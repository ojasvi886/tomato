package com.tomato.live.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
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
                                        .addProperty("request_id", new StringSchema())))
                        .addSchemas("TrackingEvent", new ObjectSchema()
                                .addProperty("id", new StringSchema().description("SSE event ID; use as Last-Event-ID on reconnect"))
                                .addProperty("event", new StringSchema().description("status, location, eta, or delay"))
                                .addProperty("data", new ObjectSchema())));
    }
}
