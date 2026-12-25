package com.tomato.live.support;

import com.tomato.live.api.ApiException;
import com.tomato.live.orders.FoodOrder;
import com.tomato.live.orders.FoodOrderRepository;
import jakarta.validation.Valid;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@RestController
@RequestMapping("/api/support")
@SecurityRequirement(name = "bearerAuth")
public class SupportController {
    private final FoodOrderRepository orders;
    private final JdbcTemplate jdbc;
    private final OpenRouterSupportService openRouter;
    public SupportController(FoodOrderRepository orders, JdbcTemplate jdbc, OpenRouterSupportService openRouter) {
        this.orders = orders; this.jdbc = jdbc; this.openRouter = openRouter;
    }

    @PostMapping("/ask")
    @Operation(summary = "Ask about an order", description = "Customer-scoped status/location and delay answers use order "
            + "and event data. Admin may inspect any order. Response includes toolsUsed and evidence facts.")
    public SupportResponse ask(@Valid @RequestBody SupportRequest request, @AuthenticationPrincipal Jwt jwt) {
        UUID actor = UUID.fromString(jwt.getSubject());
        String role = jwt.getClaimAsString("role");
        FoodOrder order = orders.findById(request.orderId()).orElseThrow(() -> new ApiException(
                HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found"));
        if (!"ADMIN".equals(role) && !order.getCustomerId().equals(actor)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ORDER_ACCESS_DENIED", "Support can only access your orders");
        }
        String question = request.question().toLowerCase(java.util.Locale.ROOT);
        boolean delay = question.contains("late") || question.contains("delay") || question.contains("why");
        boolean locationQuestion = question.contains("where") || question.contains("location")
                || question.contains("status") || question.contains("track");
        var tools = new ArrayList<String>();
        tools.add("getOrderForCustomer");
        var facts = new LinkedHashMap<String, Object>();
        facts.put("status", order.getStatus().name());
        facts.put("payment_status", order.getPaymentStatus().name());
        String answer;
        if (delay) {
            tools.add("getOrderTimeline"); tools.add("classifyDelay");
            var timeline = jdbc.query("SELECT event_type,payload::text,created_at FROM order_events WHERE order_id=? ORDER BY id",
                    (rs, row) -> Map.of("event", rs.getString(1), "data", rs.getString(2), "at", rs.getTimestamp(3).toInstant().toString()), order.getId());
            String category;
            String evidence;
            if (order.getPaymentStatus() == FoodOrder.PaymentStatus.PENDING) { category="PAYMENT_PENDING"; evidence="Payment has not succeeded"; }
            else if (order.getStatus() == FoodOrder.Status.ACCEPTED && acceptedAt(order) != null
                    && Duration.between(acceptedAt(order), Instant.now()).toMinutes() > 20) { category="PREPARATION_OVERDUE"; evidence="Order has remained accepted for over 20 minutes"; }
            else if (order.getStatus() == FoodOrder.Status.READY && order.getAssignedRiderId() == null) { category="DISPATCH_WAITING"; evidence="No rider is assigned while the order is ready"; }
            else if (order.getStatus() == FoodOrder.Status.PICKED_UP) { category="RIDER_TRAVEL"; evidence="The rider has picked up the order"; }
            else { category="INSUFFICIENT_DATA"; evidence="Available order events do not show a confirmed delay"; }
            facts.put("delay_category", category); facts.put("evidence", evidence); facts.put("timeline", timeline);
            answer = evidence + ". Current order status: " + order.getStatus() + ".";
        } else if (locationQuestion) {
            tools.add("getLatestRiderLocation");
            if (order.getAssignedRiderId() == null) answer = "Your order is " + order.getStatus() + "; a rider has not been assigned yet.";
            else {
                var location = jdbc.query("SELECT latitude,longitude,last_seen_at FROM actors WHERE id=?",
                        rs -> rs.next() ? new Object[]{rs.getObject(1), rs.getObject(2), rs.getTimestamp(3)} : null,
                        order.getAssignedRiderId());
                if (location == null || location[0] == null || location[1] == null || location[2] == null) {
                    answer = "Your order is " + order.getStatus() + "; the rider's location is not available yet.";
                } else {
                    var seenAt = ((java.sql.Timestamp) location[2]).toInstant();
                    if (seenAt.isBefore(Instant.now().minusSeconds(60))) {
                        facts.put("location_stale", true);
                        facts.put("last_seen_at", seenAt.toString());
                        answer = "Your order is " + order.getStatus() + "; the rider's last location update is stale, so I cannot provide a current location.";
                    } else {
                        var point = Map.of("lat", location[0], "lng", location[1], "seen_at", seenAt.toString());
                        facts.put("rider_location", point);
                        answer = "Your order is " + order.getStatus() + "; the latest rider location is " + point.get("lat") + ", " + point.get("lng") + ".";
                    }
                }
            }
        } else {
            answer = "I can help with order status, rider location, or a delay. Please ask one of those questions.";
        }
        var modelAnswer = openRouter.answer(request.question(), facts);
        if (modelAnswer.isPresent()) {
            answer = modelAnswer.get();
            tools.clear();
            String selected = delay ? "get_delay_evidence" : locationQuestion ? "get_latest_rider_location" : "get_order_status";
            tools.add(selected);
        }
        tools.forEach(tool -> org.slf4j.LoggerFactory.getLogger(SupportController.class).info("support_tool={} order_id={}", tool, order.getId()));
        return new SupportResponse(answer, tools, facts);
    }
    private Instant acceptedAt(FoodOrder order) {
        return jdbc.query("SELECT created_at FROM order_events WHERE order_id=? AND event_type='status' "
                        + "AND payload->>'status'='ACCEPTED' ORDER BY id LIMIT 1",
                rs -> rs.next() ? rs.getTimestamp(1).toInstant() : null, order.getId());
    }
    public record SupportRequest(@JsonProperty("order_id") @NotNull UUID orderId, @NotBlank String question) {}
    public record SupportResponse(String answer, java.util.List<String> toolsUsed, Map<String,Object> facts) {}
}
