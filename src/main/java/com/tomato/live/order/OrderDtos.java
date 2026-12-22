package com.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class OrderDtos {

    record Item(
            @NotBlank @Size(max = 100) String name,
            @NotNull @Min(1) @Max(100) Integer quantity,
            @NotNull @DecimalMin("0.01") @Digits(integer = 6, fraction = 2) BigDecimal price) {
    }

    record Point(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    /** drop is optional; the customer's saved location is used without it. */
    record CreateOrder(
            @JsonProperty("restaurant_id") @NotNull UUID restaurantId,
            @NotEmpty @Size(max = 50) List<@NotNull @Valid Item> items,
            @Valid Point drop) {
    }

    record StatusChange(@NotNull OrderStatus status) {
    }

    record OrderView(
            UUID id,
            OrderStatus status,
            BigDecimal total,
            @JsonProperty("payment_status") String paymentStatus,
            @JsonProperty("customer_id") UUID customerId,
            @JsonProperty("restaurant_id") UUID restaurantId,
            @JsonProperty("rider_id") UUID riderId,
            @JsonProperty("drop_lat") double dropLat,
            @JsonProperty("drop_lng") double dropLng,
            @JsonProperty("created_at") Instant createdAt,
            List<Item> items) {
    }

    private OrderDtos() {
    }
}
