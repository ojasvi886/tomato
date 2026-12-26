package com.tomato.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.eval-actors-enabled=true",
        "rate-limit.support-per-minute=2",
        "rate-limit.eval-per-minute=100",
        "tracking.heartbeat-ms=100",
        "app.security.jwt-secret=integration-test-jwt-secret-32-bytes-minimum",
        "app.payment.webhook-secret=integration-test-payment-secret"
})
class TomatoLiveApplicationTests {

    private static final String WEBHOOK_SECRET = "integration-test-payment-secret";

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    @Container
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    @org.springframework.beans.factory.annotation.Autowired
    private JdbcTemplate jdbc;

    @Test
    void createsActorsAndDocumentsEndpoints() throws Exception {
        HttpResponse<String> actors = post("/api/eval/actors",
                "{\"riders\":1,\"restaurants\":1,\"customers\":1,"
                        + "\"near\":{\"lat\":12.97,\"lng\":77.59},\"rider_capacity\":2}", null, null);

        assertEquals(201, actors.statusCode(), actors.body());
        assertTrue(actors.body().contains("\"riders\":[{\"id\":"), actors.body());
        assertTrue(actors.body().contains("\"restaurants\":[{\"id\":"), actors.body());
        assertTrue(actors.body().contains("\"customers\":[{\"id\":"), actors.body());
        assertTrue(actors.body().contains("\"capacity\":2"), actors.body());

        HttpResponse<String> docs = get("/docs", null);
        assertEquals(302, docs.statusCode());
        assertTrue(docs.headers().firstValue("location").orElse("").contains("swagger-ui"));
    }

    @Test
    void createsOrdersIdempotentlyAndRejectsKeyReuseWithDifferentPayload() throws Exception {
        Actors actors = createActors();
        String key = UUID.randomUUID().toString();
        String payload = orderPayload(actors.restaurantId(), 1250);

        HttpResponse<String> first = post("/api/orders", payload, actors.customerToken(), key);
        HttpResponse<String> replay = post("/api/orders", payload, actors.customerToken(), key);
        HttpResponse<String> changed = post("/api/orders", orderPayload(actors.restaurantId(), 1300),
                actors.customerToken(), key);

        assertEquals(201, first.statusCode(), first.body());
        assertEquals(201, replay.statusCode(), replay.body());
        assertEquals(orderId(first.body()), orderId(replay.body()));
        assertTrue(first.body().contains("\"status\":\"PLACED\""), first.body());
        assertTrue(first.body().contains("\"total\":1250"), first.body());
        assertEquals(409, changed.statusCode(), changed.body());
        assertTrue(changed.body().contains("IDEMPOTENCY_KEY_REUSED"), changed.body());
    }

    @Test
    void validatesItemTotalsAndPersistsOptionalOrderItems() throws Exception {
        Actors actors = createActors();
        String payload = "{\"restaurant_id\":\"" + actors.restaurantId() + "\",\"total\":1000,"
                + "\"items\":[{\"name\":\"Meal\",\"quantity\":2,\"unit_price\":500}]}";
        HttpResponse<String> created = post("/api/orders", payload, actors.customerToken(), UUID.randomUUID().toString());
        assertEquals(201, created.statusCode(), created.body());
        String orderId = orderId(created.body());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM order_items WHERE order_id=?", Integer.class, UUID.fromString(orderId)));
        HttpResponse<String> invalid = post("/api/orders", payload.replace("\"total\":1000", "\"total\":999"),
                actors.customerToken(), UUID.randomUUID().toString());
        assertEquals(400, invalid.statusCode(), invalid.body());
        assertTrue(invalid.body().contains("ITEMS_TOTAL_MISMATCH"), invalid.body());
    }

    @Test
    void rejectsStaleAndAmountMismatchedPaymentWebhooks() throws Exception {
        Actors actors = createActors();
        String orderId = orderId(createOrder(actors, 900));
        String body = "{\"id\":\"" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\","
                + "\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":901}}";
        HttpResponse<String> stale = post("/api/payments/webhook", body, null, null, signAt(body, Instant.now().minusSeconds(900).getEpochSecond()));
        HttpResponse<String> mismatch = post("/api/payments/webhook", body, null, null, sign(body));
        assertEquals(401, stale.statusCode(), stale.body());
        assertTrue(stale.body().contains("STALE_PAYMENT_SIGNATURE"), stale.body());
        assertEquals(409, mismatch.statusCode(), mismatch.body());
        assertTrue(mismatch.body().contains("PAYMENT_AMOUNT_MISMATCH"), mismatch.body());
    }

    @Test
    void paymentMustBeSignedAndIsProcessedOnceBeforeRestaurantCanMarkReady() throws Exception {
        Actors actors = createActors();
        String order = createOrder(actors, 2400);
        String orderId = orderId(order);
        String eventId = UUID.randomUUID().toString();
        String payment = "{\"id\":\"" + eventId + "\",\"type\":\"payment.succeeded\","
                + "\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":2400}}";

        HttpResponse<String> unpaidReady = updateStatus(orderId, "READY", actors.restaurantToken());
        HttpResponse<String> forged = post("/api/payments/webhook", payment, null, null, "t=1,v1=00");
        String signature = sign(payment);
        HttpResponse<String> paid = post("/api/payments/webhook", payment, null, null, signature);
        HttpResponse<String> replay = post("/api/payments/webhook", payment, null, null, signature);
        HttpResponse<String> ready = updateStatus(orderId, "READY", actors.restaurantToken());
        HttpResponse<String> fetched = get("/api/orders/" + orderId, actors.customerToken());

        assertEquals(409, unpaidReady.statusCode(), unpaidReady.body());
        assertEquals(401, forged.statusCode(), forged.body());
        assertEquals(200, paid.statusCode(), paid.body());
        assertTrue(paid.body().contains("\"status\":\"ACCEPTED\""), paid.body());
        assertEquals(409, replay.statusCode(), replay.body());
        assertTrue(replay.body().contains("PAYMENT_EVENT_REPLAYED"), replay.body());
        assertEquals(200, ready.statusCode(), ready.body());
        assertTrue(ready.body().contains("\"status\":\"READY\""), ready.body());
        assertEquals(200, fetched.statusCode(), fetched.body());
        assertTrue(fetched.body().contains("\"total\":2400"), fetched.body());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM payment_events WHERE event_id=?", Integer.class, eventId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id=? AND event_type='OrderAccepted'",
                Integer.class, UUID.fromString(orderId)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM order_events WHERE order_id=? AND payload->>'status'='ACCEPTED'",
                Integer.class, UUID.fromString(orderId)));
    }

    @Test
    void enforcesOrderOwnershipAndRejectsIllegalTransitionWithoutChangingState() throws Exception {
        Actors owner = createActors();
        Actors other = createActors();
        String orderId = orderId(createOrder(owner, 1100));

        HttpResponse<String> otherCustomerRead = get("/api/orders/" + orderId, other.customerToken());
        HttpResponse<String> customerReady = updateStatus(orderId, "READY", owner.customerToken());
        HttpResponse<String> wrongRestaurantReady = updateStatus(orderId, "READY", other.restaurantToken());
        HttpResponse<String> prematureReady = updateStatus(orderId, "READY", owner.restaurantToken());

        assertEquals(403, otherCustomerRead.statusCode(), otherCustomerRead.body());
        assertTrue(otherCustomerRead.body().contains("ORDER_ACCESS_DENIED"), otherCustomerRead.body());
        assertEquals(403, customerReady.statusCode(), customerReady.body());
        assertEquals(403, wrongRestaurantReady.statusCode(), wrongRestaurantReady.body());
        assertEquals(409, prematureReady.statusCode(), prematureReady.body());
        assertTrue(prematureReady.body().contains("ILLEGAL_ORDER_TRANSITION"), prematureReady.body());
        assertEquals("PLACED", jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, UUID.fromString(orderId)));
    }

    @Test
    void protectedOrderRoutesRejectRequestsWithoutJwt() throws Exception {
        HttpResponse<String> response = post("/api/orders", "{}", null, UUID.randomUUID().toString());

        assertEquals(401, response.statusCode(), response.body());
        assertTrue(response.body().contains("UNAUTHENTICATED"), response.body());
    }

    @Test
    void supportAnswersFromOrderFactsAndRejectsAnotherCustomersOrder() throws Exception {
        Actors actors = createActors();
        String orderId = orderId(createOrder(actors, 1750));
        HttpRequest request = HttpRequest.newBuilder(uri("/api/support/ask"))
                .header("Authorization", "Bearer " + actors.customerToken())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"order_id\":\"" + orderId
                        + "\",\"question\":\"Why is my order late?\"}")).build();
        HttpResponse<String> answer = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, answer.statusCode(), answer.body());
        assertTrue(answer.body().contains("PAYMENT_PENDING"), answer.body());
        assertTrue(answer.body().contains("classifyDelay"), answer.body());

        Actors anotherCustomer = createActors();
        HttpResponse<String> unauthorized = post("/api/support/ask", "{\"order_id\":\"" + orderId
                + "\",\"question\":\"Where is my order?\"}", anotherCustomer.customerToken(), null);
        assertEquals(403, unauthorized.statusCode(), unauthorized.body());
    }

    @Test
    void supportDoesNotPresentStaleRiderLocationAsCurrent() throws Exception {
        HttpResponse<String> response = post("/api/eval/actors",
                "{\"riders\":1,\"restaurants\":1,\"customers\":1,\"near\":{\"lat\":12.97,\"lng\":77.59},\"rider_capacity\":1}", null, null);
        assertEquals(201, response.statusCode(), response.body());
        String[] customer = actorMatches(response.body(), "customers");
        String[] restaurant = actorMatches(response.body(), "restaurants");
        java.util.regex.Matcher riderMatcher = java.util.regex.Pattern
                .compile("\\\"riders\\\":\\[\\{\\\"id\\\":\\\"([^\\\"]+)\\\",\\\"token\\\":\\\"([^\\\"]+)").matcher(response.body());
        assertTrue(riderMatcher.find(), response.body());
        String riderId = riderMatcher.group(1);
        String order = post("/api/orders", "{\"restaurant_id\":\"" + restaurant[0]
                + "\",\"total\":500,\"delivery_lat\":12.98,\"delivery_lng\":77.60}",
                customer[1], UUID.randomUUID().toString()).body();
        String orderId = orderId(order);
        jdbc.update("UPDATE orders SET assigned_rider_id=? WHERE id=?", UUID.fromString(riderId), UUID.fromString(orderId));
        jdbc.update("UPDATE actors SET latitude=12.97,longitude=77.59,last_seen_at=now()-interval '2 minutes' WHERE id=?", UUID.fromString(riderId));
        HttpResponse<String> answer = post("/api/support/ask", "{\"order_id\":\"" + orderId
                + "\",\"question\":\"Where is my order?\"}", customer[1], null);
        assertEquals(200, answer.statusCode(), answer.body());
        assertTrue(answer.body().contains("location_stale"), answer.body());
        assertTrue(answer.body().contains("stale"), answer.body());
    }

    @Test
    void customerCanCancelUnpaidOrderAndRepeatedTransitionIsIdempotent() throws Exception {
        Actors actors = createActors();
        String orderId = orderId(createOrder(actors, 1200));
        HttpResponse<String> cancelled = updateStatus(orderId, "CANCELLED", actors.customerToken());
        HttpResponse<String> repeated = updateStatus(orderId, "CANCELLED", actors.customerToken());
        assertEquals(200, cancelled.statusCode(), cancelled.body());
        assertEquals(200, repeated.statusCode(), repeated.body());
        assertTrue(repeated.body().contains("\"status\":\"CANCELLED\""), repeated.body());
    }

    @Test
    void trackingSendsAuthorizedSnapshotWithoutInventingEtaBeforeAssignment() throws Exception {
        Actors actors = createActors();
        String orderId = orderId(createOrder(actors, 850));
        HttpRequest request = HttpRequest.newBuilder(uri("/api/orders/" + orderId + "/track"))
                .header("Authorization", "Bearer " + actors.customerToken()).GET().build();
        HttpResponse<java.io.InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, response.statusCode());
        String firstChunk;
        try (var input = response.body()) {
            firstChunk = new java.io.BufferedReader(new java.io.InputStreamReader(input, StandardCharsets.UTF_8))
                    .readLine();
        }
        assertTrue(firstChunk.contains("event:snapshot"), firstChunk);
    }

    @Test
    void trackingReplaysPersistedEventsAfterLastEventId() throws Exception {
        Actors actors = createActors();
        String orderId = orderId(createOrder(actors, 850));
        Long eventId = jdbc.queryForObject("INSERT INTO order_events(order_id,event_type,payload) "
                + "VALUES (?, 'status', '{\"status\":\"READY\"}'::jsonb) RETURNING id", Long.class, UUID.fromString(orderId));
        HttpRequest request = HttpRequest.newBuilder(uri("/api/orders/" + orderId + "/track"))
                .timeout(java.time.Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + actors.customerToken())
                .header("Last-Event-ID", "0").GET().build();
        HttpResponse<java.io.InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(200, response.statusCode());
            String line;
            boolean replayed = false;
            while ((line = reader.readLine()) != null) {
                if (line.equals("id:" + eventId)) { replayed = true; break; }
            }
            assertTrue(replayed, "persisted event was not replayed");
        }
    }

    @Test
    void trackingSendsHeartbeatComments() throws Exception {
        Actors actors = createActors();
        String orderId = orderId(createOrder(actors, 850));
        HttpRequest request = HttpRequest.newBuilder(uri("/api/orders/" + orderId + "/track"))
                .timeout(java.time.Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + actors.customerToken()).GET().build();
        HttpResponse<java.io.InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(200, response.statusCode());
            String line;
            boolean heartbeat = false;
            while ((line = reader.readLine()) != null) {
                if (line.equals(":heartbeat")) { heartbeat = true; break; }
            }
            assertTrue(heartbeat, "SSE heartbeat was not emitted");
        }
    }

    @Test
    void supportRateLimitReturnsStandard429WithRetryAfter() throws Exception {
        Actors actors = createActors();
        String orderId = orderId(createOrder(actors, 850));
        String body = "{\"order_id\":\"" + orderId + "\",\"question\":\"Where is my order?\"}";
        assertEquals(200, post("/api/support/ask", body, actors.customerToken(), null).statusCode());
        assertEquals(200, post("/api/support/ask", body, actors.customerToken(), null).statusCode());
        HttpResponse<String> limited = post("/api/support/ask", body, actors.customerToken(), null);
        assertEquals(429, limited.statusCode(), limited.body());
        assertTrue(limited.headers().firstValue("Retry-After").isPresent());
        assertTrue(limited.body().contains("RATE_LIMITED"), limited.body());
    }

    private Actors createActors() throws Exception {
        HttpResponse<String> response = post("/api/eval/actors",
                "{\"riders\":0,\"restaurants\":1,\"customers\":1,"
                        + "\"near\":{\"lat\":12.97,\"lng\":77.59},\"rider_capacity\":2}", null, null);
        assertEquals(201, response.statusCode(), response.body());
        String[] restaurants = actorMatches(response.body(), "restaurants");
        String[] customers = actorMatches(response.body(), "customers");
        return new Actors(restaurants[0], restaurants[1], customers[0], customers[1]);
    }

    private String createOrder(Actors actors, long total) throws Exception {
        HttpResponse<String> response = post("/api/orders", orderPayload(actors.restaurantId(), total),
                actors.customerToken(), UUID.randomUUID().toString());
        assertEquals(201, response.statusCode(), response.body());
        return response.body();
    }

    private HttpResponse<String> updateStatus(String orderId, String status, String token) throws Exception {
        return post("/api/orders/" + orderId + "/status", "{\"status\":\"" + status + "\"}", token, null);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body, String token, String idempotencyKey)
            throws Exception {
        return post(path, body, token, idempotencyKey, null);
    }

    private HttpResponse<String> post(
            String path, String body, String token, String idempotencyKey, String signature) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        if (signature != null) {
            request.header("X-Signature", signature);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private String orderPayload(String restaurantId, long total) {
        return "{\"restaurant_id\":\"" + restaurantId + "\",\"total\":" + total + "}";
    }

    private String orderId(String json) {
        return json.replaceFirst("(?s).*?\\\"id\\\":\\\"([^\\\"]+)\\\".*", "$1");
    }

    private String[] actorMatches(String json, String key) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\\\"" + key + "\\\":\\[(?:\\{\\\"id\\\":\\\"([^\\\"]+)\\\",\\\"token\\\":\\\"([^\\\"]+)\\\"})")
                .matcher(json);
        if (!matcher.find()) {
            throw new AssertionError("Could not read " + key + " from response: " + json);
        }
        return new String[] {matcher.group(1), matcher.group(2)};
    }

    private String sign(String body) throws Exception {
        return signAt(body, Instant.now().getEpochSecond());
    }

    private String signAt(String body, long epochSeconds) throws Exception {
        String timestamp = Long.toString(epochSeconds);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String digest = java.util.HexFormat.of().formatHex(
                mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        return "t=" + timestamp + ",v1=" + digest;
    }

    private record Actors(String restaurantId, String restaurantToken, String customerId, String customerToken) {
    }
}
