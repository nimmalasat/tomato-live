package com.tomato.live.order;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Read-only order facts for other modules. Callers must check access themselves. */
@Service
public class OrderReader {

    public record Facts(UUID id, String status, UUID customerId, UUID restaurantId, UUID riderId,
            double restaurantLat, double restaurantLng, double dropLat, double dropLng,
            int prepMinutes, Instant acceptedAt) {
    }

    private final JdbcClient jdbc;

    OrderReader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Facts> find(UUID orderId) {
        return jdbc.sql("""
                SELECT o.id, o.status, o.customer_id, o.restaurant_id, o.rider_id, o.drop_lat, o.drop_lng,
                       r.lat, r.lng, r.prep_minutes,
                       (SELECT min(h.at) FROM order_status_history h
                         WHERE h.order_id = o.id AND h.to_status = 'ACCEPTED') AS accepted_at
                FROM orders o JOIN restaurants r ON r.user_id = o.restaurant_id
                WHERE o.id = ?""")
                .param(orderId)
                .query((rs, n) -> {
                    OffsetDateTime accepted = rs.getObject("accepted_at", OffsetDateTime.class);
                    return new Facts(rs.getObject("id", UUID.class), rs.getString("status"),
                            rs.getObject("customer_id", UUID.class), rs.getObject("restaurant_id", UUID.class),
                            rs.getObject("rider_id", UUID.class), rs.getDouble("lat"), rs.getDouble("lng"),
                            rs.getDouble("drop_lat"), rs.getDouble("drop_lng"), rs.getInt("prep_minutes"),
                            accepted == null ? null : accepted.toInstant());
                })
                .optional();
    }
}
