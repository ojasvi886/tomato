package com.tomato.live.orders;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class FoodOrder {

    public enum Status {
        PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED
    }

    public enum PaymentStatus {
        PENDING, SUCCEEDED, FAILED
    }

    @Id
    private UUID id;

    @Column(name = "customer_id", nullable = false)
    private UUID customerId;

    @Column(name = "restaurant_id", nullable = false)
    private UUID restaurantId;

    @Column(name = "assigned_rider_id")
    private UUID assignedRiderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false, length = 20)
    private PaymentStatus paymentStatus;

    @Column(nullable = false)
    private long total;

    @Column(name = "delivery_latitude")
    private Double deliveryLatitude;

    @Column(name = "delivery_longitude")
    private Double deliveryLongitude;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected FoodOrder() {
        // Required by JPA.
    }

    public static FoodOrder placed(UUID customerId, UUID restaurantId, long total, Double deliveryLatitude, Double deliveryLongitude) {
        FoodOrder order = new FoodOrder();
        order.id = UUID.randomUUID();
        order.customerId = customerId;
        order.restaurantId = restaurantId;
        order.status = Status.PLACED;
        order.paymentStatus = PaymentStatus.PENDING;
        order.total = total;
        order.deliveryLatitude = deliveryLatitude;
        order.deliveryLongitude = deliveryLongitude;
        order.createdAt = Instant.now();
        order.updatedAt = order.createdAt;
        return order;
    }

    public void markPaymentSucceeded() {
        if (status != Status.PLACED || paymentStatus != PaymentStatus.PENDING) {
            throw new IllegalStateException("Payment can succeed only for a pending placed order");
        }
        paymentStatus = PaymentStatus.SUCCEEDED;
        status = Status.ACCEPTED;
        updatedAt = Instant.now();
    }

    public void transitionTo(Status nextStatus) {
        boolean allowed = switch (status) {
            case PLACED -> nextStatus == Status.CANCELLED && paymentStatus != PaymentStatus.SUCCEEDED;
            case ACCEPTED -> nextStatus == Status.READY || nextStatus == Status.CANCELLED;
            case READY -> nextStatus == Status.PICKED_UP || nextStatus == Status.CANCELLED;
            case PICKED_UP -> nextStatus == Status.DELIVERED;
            default -> false;
        };
        if (!allowed) {
            throw new IllegalStateException("Illegal order transition: " + status + " -> " + nextStatus);
        }
        status = nextStatus;
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getCustomerId() { return customerId; }
    public UUID getRestaurantId() { return restaurantId; }
    public UUID getAssignedRiderId() { return assignedRiderId; }
    public Status getStatus() { return status; }
    public PaymentStatus getPaymentStatus() { return paymentStatus; }
    public long getTotal() { return total; }
    public Double getDeliveryLatitude() { return deliveryLatitude; }
    public Double getDeliveryLongitude() { return deliveryLongitude; }
    public Instant getCreatedAt() { return createdAt; }
}
