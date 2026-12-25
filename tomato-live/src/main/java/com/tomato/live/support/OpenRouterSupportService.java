package com.tomato.live.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/** Optional, bounded model layer. It receives only facts already fetched for the authorized order. */
@Service
public class OpenRouterSupportService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OpenRouterSupportService.class);
    private static final List<Map<String, Object>> TOOLS = List.of(
            tool("get_order_status", "Read current order and payment status"),
            tool("get_latest_rider_location", "Read latest rider location and freshness"),
            tool("get_delay_evidence", "Read delay classification and event evidence"));
    private final String apiKey;
    private final String model;
    private final RestClient client;
    private final ObjectMapper mapper;

    public OpenRouterSupportService(@Value("${support.openrouter.api-key:}") String apiKey,
            @Value("${support.openrouter.model}") String model,
            @Value("${support.openrouter.base-url}") String baseUrl,
            @Value("${support.openrouter.timeout}") Duration timeout) {
        this.apiKey = apiKey;
        this.model = model;
        this.mapper = new ObjectMapper();
        var http = HttpClient.newBuilder().connectTimeout(timeout).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public Optional<SupportAnswer> answer(String question, Map<String, Object> facts) {
        if (apiKey == null || apiKey.isBlank()) return Optional.empty();
        try {
            Map<String, Object> selection = Map.of("model", model,
                    "messages", List.of(Map.of("role", "system", "content", "Select exactly one support tool. Never answer directly."),
                            Map.of("role", "user", "content", "Question: " + question)),
                    "tools", TOOLS, "tool_choice", "required", "temperature", 0);
            JsonNode first = post(selection);
            JsonNode call = first.at("/choices/0/message/tool_calls/0");
            String name = call.path("function").path("name").asText();
            if (!List.of("get_order_status", "get_latest_rider_location", "get_delay_evidence").contains(name)
                    || call.isMissingNode()) {
                log.warn("OpenRouter support returned no allowed tool call");
                return Optional.empty();
            }
            Map<String, Object> toolResult = switch (name) {
                case "get_order_status" -> Map.of("status", facts.getOrDefault("status", "unknown"), "payment_status", facts.getOrDefault("payment_status", "unknown"));
                case "get_latest_rider_location" -> Map.of("status", facts.getOrDefault("status", "unknown"),
                        "rider_location", facts.getOrDefault("rider_location", "unavailable"), "location_stale", facts.getOrDefault("location_stale", false));
                default -> Map.of("status", facts.getOrDefault("status", "unknown"),
                        "delay_category", facts.getOrDefault("delay_category", "INSUFFICIENT_DATA"), "evidence", facts.getOrDefault("evidence", "No confirmed delay evidence"));
            };
            Map<String, Object> response = Map.of("model", model, "temperature", 0,
                    "messages", List.of(Map.of("role", "system", "content", "Answer concisely using only the supplied tool result. If location is unavailable, say so. Do not claim facts absent from it."),
                            Map.of("role", "user", "content", question),
                            Map.of("role", "assistant", "content", "", "tool_calls", List.of(call)),
                            Map.of("role", "tool", "tool_call_id", call.path("id").asText(), "content", mapper.writeValueAsString(toolResult))));
            String answer = post(response).at("/choices/0/message/content").asText("").trim();
            if (answer.isBlank()) {
                log.warn("OpenRouter support returned an empty answer");
                return Optional.empty();
            }
            return Optional.of(new SupportAnswer(answer, name));
        } catch (Exception exception) {
            log.warn("OpenRouter support request failed: {}", exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public record SupportAnswer(String text, String toolName) {}

    private JsonNode post(Map<String, Object> body) throws Exception {
        String response = client.post().uri("/chat/completions").header("Authorization", "Bearer " + apiKey)
                .header("HTTP-Referer", "http://localhost").header("X-Title", "Tomato Live Support")
                .header("Content-Type", "application/json").body(mapper.writeValueAsString(body))
                .retrieve().body(String.class);
        return response == null ? mapper.createObjectNode() : mapper.readTree(response);
    }

    private static Map<String, Object> tool(String name, String description) {
        return Map.of("type", "function", "function", Map.of("name", name, "description", description,
                "parameters", Map.of("type", "object", "properties", Map.of(), "additionalProperties", false)));
    }
}
