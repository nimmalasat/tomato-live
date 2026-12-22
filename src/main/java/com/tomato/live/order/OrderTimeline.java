package com.tomato.live.order;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Read-only history for support and operations. Callers must check access themselves. */
@Service
public class OrderTimeline {

    public record Change(String status, Instant at) {
    }

    public record Times(Instant paidAt, Instant assignedAt) {
    }

    private final JdbcClient jdbc;

    OrderTimeline(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Change> history(UUID orderId) {
        return jdbc.sql("SELECT to_status, at FROM order_status_history WHERE order_id = ? ORDER BY id")
                .param(orderId)
                .query((rs, n) -> new Change(rs.getString("to_status"),
                        rs.getObject("at", OffsetDateTime.class).toInstant()))
                .list();
    }

    public Times times(UUID orderId) {
        return jdbc.sql("""
                SELECT o.assigned_at,
                       (SELECT min(p.received_at) FROM payment_events p
                         WHERE p.order_id = o.id AND p.outcome = 'PAID') AS paid_at
                FROM orders o WHERE o.id = ?""")
                .param(orderId)
                .query((rs, n) -> new Times(instant(rs.getObject("paid_at", OffsetDateTime.class)),
                        instant(rs.getObject("assigned_at", OffsetDateTime.class))))
                .single();
    }

    public Optional<UUID> latestOrderOf(UUID customerId) {
        return jdbc.sql("SELECT id FROM orders WHERE customer_id = ? ORDER BY created_at DESC LIMIT 1")
                .param(customerId).query(UUID.class).optional();
    }

    public List<UUID> recentOrders(int limit) {
        return jdbc.sql("""
                SELECT id FROM orders WHERE created_at > now() - interval '24 hours'
                ORDER BY created_at DESC LIMIT ?""")
                .param(limit).query(UUID.class).list();
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
