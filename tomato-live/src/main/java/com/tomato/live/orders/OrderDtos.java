package com.tomato.live.orders;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {
    }

    public record CreateRequest(
            @JsonProperty("restaurant_id") @NotNull UUID restaurantId,
            @Positive long total) {
    }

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
