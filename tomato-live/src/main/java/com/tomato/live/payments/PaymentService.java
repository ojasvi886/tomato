package com.tomato.live.payments;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.api.ApiException;
import com.tomato.live.orders.FoodOrder;
import com.tomato.live.orders.FoodOrderRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.tomato.live.tracking.TrackingService;

@Service
public class PaymentService {

    private final FoodOrderRepository orderRepository;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final byte[] webhookSecret;
    private final long timestampToleranceSeconds;
    private final TrackingService tracking;

    public PaymentService(
            FoodOrderRepository orderRepository,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            @Value("${app.payment.webhook-secret}") String webhookSecret,
            @Value("${app.payment.timestamp-tolerance-seconds:300}") long timestampToleranceSeconds,
            TrackingService tracking) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new IllegalStateException("Payment webhook secret must be configured");
        }
        this.orderRepository = orderRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.webhookSecret = webhookSecret.getBytes(StandardCharsets.UTF_8);
        this.timestampToleranceSeconds = timestampToleranceSeconds;
        this.tracking = tracking;
    }

    @Transactional
    public PaymentResult process(String signatureHeader, byte[] rawBody) {
        verifySignature(signatureHeader, rawBody);
        PaymentWebhook event;
        try {
            event = objectMapper.readValue(rawBody, PaymentWebhook.class);
        } catch (JacksonException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_WEBHOOK_BODY",
                    "Payment webhook body is invalid");
        }
        if (event == null || event.id() == null || event.id().isBlank()
                || !"payment.succeeded".equals(event.type()) || event.data() == null
                || event.data().orderId() == null || event.data().amount() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_WEBHOOK_EVENT",
                    "Payment webhook event is incomplete or unsupported");
        }

        String eventLockKey = "payment-event:" + event.id();
        jdbcTemplate.query("SELECT pg_advisory_xact_lock(hashtext(?))",
                (ResultSetExtractor<Void>) resultSet -> {
                    resultSet.next();
                    return null;
                }, eventLockKey);
        Integer duplicateCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_events WHERE event_id = ?", Integer.class, event.id());
        if (duplicateCount != null && duplicateCount > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_EVENT_REPLAYED",
                    "This payment event has already been processed");
        }

        FoodOrder order = orderRepository.findByIdForUpdate(event.data().orderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Payment references an unknown order"));
        if (event.data().amount() != order.getTotal()) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_AMOUNT_MISMATCH",
                    "Payment amount does not match the order total");
        }
        try {
            order.markPaymentSucceeded();
        } catch (IllegalStateException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_PAYABLE", exception.getMessage());
        }
        orderRepository.save(order);
        tracking.record(order.getId(), "status", java.util.Map.of("status", "ACCEPTED"));

        String payloadHash = sha256(rawBody);
        jdbcTemplate.update("INSERT INTO payment_events (id, event_id, order_id, payload_hash) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), event.id(), order.getId(), payloadHash);
        String outboxPayload = "{\"order_id\":\"" + order.getId() + "\",\"status\":\"ACCEPTED\"}";
        jdbcTemplate.update("INSERT INTO outbox_events (id, event_type, aggregate_id, payload) "
                        + "VALUES (?, 'OrderAccepted', ?, ?::jsonb)",
                UUID.randomUUID(), order.getId(), outboxPayload);
        return new PaymentResult(true, order.getStatus().name(), order.getId());
    }

    private void verifySignature(String header, byte[] rawBody) {
        if (header == null || rawBody == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PAYMENT_SIGNATURE",
                    "A valid payment signature is required");
        }
        String[] parts = header.split(",", -1);
        if (parts.length != 2 || !parts[0].startsWith("t=") || !parts[1].startsWith("v1=")) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PAYMENT_SIGNATURE",
                    "Payment signature header has an invalid format");
        }

        long timestamp;
        byte[] suppliedSignature;
        try {
            timestamp = Long.parseLong(parts[0].substring(2));
            suppliedSignature = HexFormat.of().parseHex(parts[1].substring(3));
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PAYMENT_SIGNATURE",
                    "Payment signature header has an invalid format");
        }
        if (Math.abs(Instant.now().getEpochSecond() - timestamp) > timestampToleranceSeconds) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "STALE_PAYMENT_SIGNATURE",
                    "Payment signature timestamp is outside the allowed window");
        }

        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret, "HmacSHA256"));
            byte[] signedBytes = (timestamp + ".").getBytes(StandardCharsets.UTF_8);
            mac.update(signedBytes);
            byte[] expectedSignature = mac.doFinal(rawBody);
            if (!MessageDigest.isEqual(expectedSignature, suppliedSignature)) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_PAYMENT_SIGNATURE",
                        "Payment signature does not match the request body");
            }
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", exception);
        }
    }

    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record PaymentResult(boolean received, String status, UUID orderId) {
    }

    public record PaymentWebhook(String id, String type, PaymentData data) {
    }

    public record PaymentData(@JsonProperty("order_id") UUID orderId, Long amount) {
    }
}
