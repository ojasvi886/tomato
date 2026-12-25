package com.tomato.live.orders;

import com.tomato.live.actors.Actor;
import com.tomato.live.actors.ActorRepository;
import com.tomato.live.api.ApiException;
import com.tomato.live.orders.OrderDtos.CreateRequest;
import com.tomato.live.orders.OrderDtos.OrderResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.tomato.live.tracking.TrackingService;

@Service
public class OrderService {

    private final FoodOrderRepository orderRepository;
    private final IdempotencyRecordRepository idempotencyRepository;
    private final ActorRepository actorRepository;
    private final JdbcTemplate jdbcTemplate;
    private final TrackingService tracking;

    public OrderService(
            FoodOrderRepository orderRepository,
            IdempotencyRecordRepository idempotencyRepository,
            ActorRepository actorRepository,
            JdbcTemplate jdbcTemplate, TrackingService tracking) {
        this.orderRepository = orderRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.actorRepository = actorRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.tracking = tracking;
    }

    @Transactional
    public OrderResponse createOrder(UUID customerId, String idempotencyKey, CreateRequest request) {
        requireActor(customerId, Actor.CUSTOMER);
        requireActor(request.restaurantId(), Actor.RESTAURANT);
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must contain between 1 and 200 characters");
        }

        if ((request.deliveryLat() == null) != (request.deliveryLng() == null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DELIVERY_LOCATION",
                    "delivery_lat and delivery_lng must be supplied together");
        }
        String requestHash = hash(request.restaurantId() + ":" + request.total() + ":"
                + request.deliveryLat() + ":" + request.deliveryLng());
        String lockKey = "order-create:" + customerId + ":" + idempotencyKey;
        jdbcTemplate.query("SELECT pg_advisory_xact_lock(hashtext(?))",
                (ResultSetExtractor<Void>) resultSet -> {
                    resultSet.next();
                    return null;
                }, lockKey);

        var prior = idempotencyRepository.findByActorIdAndIdempotencyKey(customerId, idempotencyKey);
        if (prior.isPresent()) {
            if (!MessageDigest.isEqual(prior.get().getRequestHash().getBytes(StandardCharsets.US_ASCII),
                    requestHash.getBytes(StandardCharsets.US_ASCII))) {
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                        "This Idempotency-Key was already used with a different request");
            }
            FoodOrder original = orderRepository.findById(prior.get().getOrderId())
                    .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR,
                            "IDEMPOTENCY_RECORD_INVALID", "Stored idempotency record has no order"));
            return OrderResponse.from(original);
        }

        FoodOrder order = orderRepository.saveAndFlush(
                FoodOrder.placed(customerId, request.restaurantId(), request.total(),
                        request.deliveryLat(), request.deliveryLng()));
        idempotencyRepository.saveAndFlush(
                IdempotencyRecord.create(customerId, idempotencyKey, requestHash, order.getId()));
        return OrderResponse.from(order);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID actorId, String role, UUID orderId) {
        FoodOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found"));
        if (!isParticipantOrAdmin(order, actorId, role)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ORDER_ACCESS_DENIED",
                    "You are not allowed to view this order");
        }
        return OrderResponse.from(order);
    }

    @Transactional
    public OrderResponse updateStatus(UUID actorId, String role, UUID orderId, FoodOrder.Status nextStatus) {
        FoodOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order was not found"));
        authorizeTransition(order, actorId, role, nextStatus);
        if (order.getStatus() == nextStatus) {
            return OrderResponse.from(order);
        }
        try {
            order.transitionTo(nextStatus);
        } catch (IllegalStateException exception) {
            throw new ApiException(HttpStatus.CONFLICT, "ILLEGAL_ORDER_TRANSITION", exception.getMessage());
        }
        if ((nextStatus == FoodOrder.Status.DELIVERED || nextStatus == FoodOrder.Status.CANCELLED)
                && order.getAssignedRiderId() != null) {
            int released = jdbcTemplate.update("UPDATE actors SET active_load=active_load-1 "
                    + "WHERE id=? AND role='RIDER' AND active_load > 0", order.getAssignedRiderId());
            if (released != 1) {
                throw new ApiException(HttpStatus.CONFLICT, "RIDER_CAPACITY_INVALID",
                        "Rider capacity reservation could not be released");
            }
        }
        if (nextStatus == FoodOrder.Status.READY) {
            String payload = "{\"order_id\":\"" + order.getId() + "\",\"status\":\"READY\"}";
            jdbcTemplate.update("INSERT INTO outbox_events (id, event_type, aggregate_id, payload) "
                            + "VALUES (?, 'OrderReady', ?, ?::jsonb)",
                    UUID.randomUUID(), order.getId(), payload);
            jdbcTemplate.update("INSERT INTO dispatch_jobs (id, order_id) VALUES (?, ?) "
                    + "ON CONFLICT (order_id) DO NOTHING", UUID.randomUUID(), order.getId());
        }
        tracking.record(orderId, "status", java.util.Map.of("status", nextStatus.name()));
        return OrderResponse.from(orderRepository.save(order));
    }

    private Actor requireActor(UUID id, String expectedRole) {
        Actor actor = actorRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "ACTOR_NOT_FOUND",
                        "The authenticated actor is not registered"));
        if (!actor.isEnabled() || !expectedRole.equals(actor.getRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ROLE_NOT_ALLOWED",
                    "This operation is not allowed for the authenticated actor");
        }
        return actor;
    }

    private boolean isParticipantOrAdmin(FoodOrder order, UUID actorId, String role) {
        return Actor.ADMIN.equals(role)
                || order.getCustomerId().equals(actorId)
                || order.getRestaurantId().equals(actorId)
                || actorId.equals(order.getAssignedRiderId());
    }

    private void authorizeTransition(FoodOrder order, UUID actorId, String role, FoodOrder.Status nextStatus) {
        if (Actor.ADMIN.equals(role)) {
            return;
        }
        boolean restaurantAction = Actor.RESTAURANT.equals(role)
                && order.getRestaurantId().equals(actorId)
                && (nextStatus == FoodOrder.Status.READY || nextStatus == FoodOrder.Status.CANCELLED);
        boolean riderAction = Actor.RIDER.equals(role)
                && actorId.equals(order.getAssignedRiderId())
                && (nextStatus == FoodOrder.Status.PICKED_UP || nextStatus == FoodOrder.Status.DELIVERED);
        boolean customerCancellation = Actor.CUSTOMER.equals(role)
                && order.getCustomerId().equals(actorId)
                && nextStatus == FoodOrder.Status.CANCELLED
                && (order.getStatus() == FoodOrder.Status.CANCELLED
                    || (order.getStatus() == FoodOrder.Status.PLACED
                        && order.getPaymentStatus() == FoodOrder.PaymentStatus.PENDING));
        if (!restaurantAction && !riderAction && !customerCancellation) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ROLE_NOT_ALLOWED",
                    "This actor cannot make the requested order transition");
        }
    }

    private String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
