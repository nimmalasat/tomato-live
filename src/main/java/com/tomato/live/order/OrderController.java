package com.tomato.live.order;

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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderController {

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping("/api/orders")
    @ResponseStatus(HttpStatus.CREATED)
    OrderDtos.OrderView create(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody OrderDtos.CreateOrder request) {
        return orders.create(UUID.fromString(jwt.getSubject()), key, request);
    }

    @GetMapping("/api/orders/{id}")
    OrderDtos.OrderView get(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") UUID id) {
        return orders.get(id, UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("role"));
    }

    @PostMapping("/api/orders/{id}/status")
    OrderDtos.OrderView changeStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") UUID id,
            @Valid @RequestBody OrderDtos.StatusChange change) {
        return orders.changeStatus(id, UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("role"),
                change.status());
    }
}
