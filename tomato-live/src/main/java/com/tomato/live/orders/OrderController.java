package com.tomato.live.orders;

import com.tomato.live.orders.OrderDtos.CreateRequest;
import com.tomato.live.orders.OrderDtos.OrderResponse;
import com.tomato.live.orders.OrderDtos.StatusRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse create(
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateRequest request) {
        return orderService.createOrder(UUID.fromString(jwt.getSubject()), idempotencyKey, request);
    }

    @GetMapping("/{id}")
    public OrderResponse get(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID id) {
        return orderService.getOrder(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("role"), id);
    }

    @PostMapping("/{id}/status")
    public OrderResponse updateStatus(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID id,
            @Valid @RequestBody StatusRequest request) {
        return orderService.updateStatus(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("role"),
                id, request.status());
    }
}
