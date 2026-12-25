package com.tomato.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomato.live.support.OpenRouterSupportService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OpenRouterSupportServiceTests {
    private HttpServer server;

    @AfterEach void stopServer() { if (server != null) server.stop(0); }

    @Test void selectsEachAllowedToolAndReturnsGroundedAnswer() throws Exception {
        String[] tools = {"get_order_status", "get_latest_rider_location", "get_delay_evidence"};
        String[] questions = {"What is my order status?", "Where is my rider?", "Why is my order delayed?"};
        for (int index = 0; index < tools.length; index++) {
            String tool = tools[index];
            AtomicInteger calls = new AtomicInteger();
            java.util.concurrent.atomic.AtomicReference<String> responseBody = new java.util.concurrent.atomic.AtomicReference<>();
            start(body -> {
                if (calls.getAndIncrement() == 0) return "{\"choices\":[{\"message\":{\"tool_calls\":[{\"id\":\"call-1\",\"type\":\"function\",\"function\":{\"name\":\"" + tool + "\",\"arguments\":\"{}\"}}]}}]}";
                responseBody.set(body);
                return "{\"choices\":[{\"message\":{\"content\":\"Grounded support reply\"}}]}";
            });
            var service = service();
            var result = service.answer(questions[index], Map.of("status", "READY", "payment_status", "PAID",
                    "delay_category", "DISPATCH_WAITING", "evidence", "No rider is assigned", "rider_location", "unavailable"));
            assertTrue(result.isPresent());
            assertEquals(tool, result.get().toolName());
            assertEquals("Grounded support reply", result.get().text());
            assertEquals(2, calls.get());
            String groundedFact = switch (tool) {
                case "get_order_status" -> "READY";
                case "get_latest_rider_location" -> "rider_location";
                default -> "DISPATCH_WAITING";
            };
            assertTrue(responseBody.get().contains(groundedFact), responseBody.get());
            server.stop(0); server = null;
        }
    }

    @Test void rejectsInvalidToolAndFallsBackOnProviderFailure() throws Exception {
        start(body -> "{\"choices\":[{\"message\":{\"tool_calls\":[{\"id\":\"x\",\"function\":{\"name\":\"write_order\",\"arguments\":\"{}\"}}]}}]}");
        assertTrue(service().answer("question", Map.of()).isEmpty());
        server.stop(0); server = null;
        start(body -> null);
        assertTrue(service().answer("question", Map.of()).isEmpty());
    }

    @Test void missingKeyDoesNotCallProvider() {
        var service = new OpenRouterSupportService("", "test-model", "http://127.0.0.1:1", Duration.ofMillis(100));
        assertTrue(service.answer("question", Map.of()).isEmpty());
    }

    private OpenRouterSupportService service() {
        return new OpenRouterSupportService("test-key", "test-model", "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(1));
    }

    private void start(java.util.function.Function<String, String> responder) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String response = responder.apply(body);
            if (response == null) response = "provider unavailable";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            int status = response.startsWith("provider") ? 503 : 200;
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }
}
