package com.tomato.live.orders;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.DecimalMax;
import java.util.List;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {
    }

    public record CreateRequest(
            @JsonProperty("restaurant_id") @NotNull UUID restaurantId,
            @Positive long total,
            @JsonProperty("delivery_lat") @DecimalMin("-90.0") @DecimalMax("90.0") Double deliveryLat,
            @JsonProperty("delivery_lng") @DecimalMin("-180.0") @DecimalMax("180.0") Double deliveryLng,
            @Valid @Size(max = 100) List<OrderItemRequest> items) {
    }

    public record OrderItemRequest(@NotBlank @Size(max=200) String name, @Positive int quantity,
            @JsonProperty("unit_price") @Positive long unitPrice) {}

    public record StatusRequest(@NotNull FoodOrder.Status status) {
    }

    public record OrderResponse(
            UUID id,
            FoodOrder.Status status,
            long total,
            @JsonProperty("payment_status") FoodOrder.PaymentStatus paymentStatus) {

        public static OrderResponse from(FoodOrder order) {
            return new OrderResponse(order.getId(), order.getStatus(), order.getTotal(), order.getPaymentStatus());
        }
    }
}
