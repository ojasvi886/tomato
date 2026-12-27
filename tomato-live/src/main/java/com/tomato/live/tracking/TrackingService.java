package com.tomato.live.tracking;

import tools.jackson.databind.ObjectMapper;
import com.tomato.live.api.ApiException;
import com.tomato.live.orders.FoodOrder;
import com.tomato.live.orders.FoodOrderRepository;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrackingService {
    private final FoodOrderRepository orders;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final double averageSpeedKmh;

    public TrackingService(FoodOrderRepository orders, JdbcTemplate jdbc, ObjectMapper mapper,
            @org.springframework.beans.factory.annotation.Value("${eta.average-speed-kmh:25}") double averageSpeedKmh) {
        this.orders = orders;
        this.jdbc = jdbc;
        this.mapper = mapper;
        if (averageSpeedKmh <= 0) throw new IllegalArgumentException("ETA average speed must be positive");
        this.averageSpeedKmh = averageSpeedKmh;
    }

    @Transactional(readOnly = true)
    public FoodOrder authorize(UUID orderId, UUID actorId, String role) {
        FoodOrder order = orders.findById(orderId).orElseThrow(() -> new ApiException(
                HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found"));
        if (!"ADMIN".equals(role) && !order.getCustomerId().equals(actorId)
                && !order.getRestaurantId().equals(actorId) && !actorId.equals(order.getAssignedRiderId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ORDER_ACCESS_DENIED", "You are not allowed to track this order");
        }
        return order;
    }

    public long latestId(UUID orderId) {
        Long id = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM order_events WHERE order_id=?", Long.class, orderId);
        return id == null ? 0 : id;
    }

    @Transactional(readOnly = true)
    public java.util.List<StoredEvent> eventsAfter(UUID orderId, long afterId) {
        return jdbc.query("SELECT id, event_type, payload::text FROM order_events WHERE order_id=? AND id>? ORDER BY id LIMIT 100",
                (rs, row) -> new StoredEvent(rs.getLong(1), rs.getString(2), rs.getString(3)), orderId, afterId);
    }

    @Transactional
    public void record(UUID orderId, String type, Map<String, ?> payload) {
        try {
            jdbc.update("INSERT INTO order_events(order_id,event_type,payload) VALUES (?, ?, ?::jsonb)",
                    orderId, type, mapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException("Could not record tracking event", e);
        }
    }

    public long etaSeconds(FoodOrder order) {
        if (order.getAssignedRiderId() == null || order.getDeliveryLatitude() == null) return -1;
        var location = jdbc.query("SELECT latitude, longitude, last_seen_at FROM actors WHERE id=?",
                rs -> rs.next() ? new Object[]{rs.getObject(1), rs.getObject(2), rs.getTimestamp(3)} : null,
                order.getAssignedRiderId());
        if (location == null || location[0] == null || location[1] == null || location[2] == null) return -1;
        var seen = ((java.sql.Timestamp) location[2]).toInstant();
        if (seen.isBefore(java.time.Instant.now().minus(Duration.ofSeconds(60)))) return -1;
        double lat = ((Number) location[0]).doubleValue();
        double lng = ((Number) location[1]).doubleValue();
        double distance = haversine(lat, lng, order.getDeliveryLatitude(), order.getDeliveryLongitude());
        double distanceKm = distance / 1000.0;
        return Math.max(60, Math.round(distanceKm / averageSpeedKmh * 3600));
    }

    private double haversine(double a, double b, double c, double d) {
        double x = Math.toRadians(c-a), y = Math.toRadians(d-b);
        double h = Math.sin(x/2)*Math.sin(x/2) + Math.cos(Math.toRadians(a))*Math.cos(Math.toRadians(c))*Math.sin(y/2)*Math.sin(y/2);
        return 6371000 * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1-h));
    }

    public record StoredEvent(long id, String type, String payload) {}
}
