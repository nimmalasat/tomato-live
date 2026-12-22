package com.tomato.live.order;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.dispatch.DispatchQueue;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderService {

    private final JdbcClient jdbc;

    private final DispatchQueue dispatchQueue;

    OrderService(JdbcClient jdbc, DispatchQueue dispatchQueue) {
        this.jdbc = jdbc;
        this.dispatchQueue = dispatchQueue;
    }

    @Transactional
    OrderDtos.OrderView create(UUID customerId, String key, OrderDtos.CreateOrder request) {
        if (key.isBlank() || key.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Idempotency-Key must have 1 to 200 characters");
        }
        UUID orderId = UUID.randomUUID();
        String hash = sha256(request.toString());

        // Claim the key first. A concurrent request with the same key waits here until we commit.
        int claimed = jdbc.sql("""
                INSERT INTO idempotency_keys (customer_id, idem_key, request_hash, order_id)
                VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                .param(customerId).param(key).param(hash).param(orderId)
                .update();
        if (claimed == 0) {
            return replay(customerId, key, hash);
        }

        long restaurants = jdbc.sql("SELECT count(*) FROM restaurants WHERE user_id = ?")
                .param(request.restaurantId()).query(Long.class).single();
        if (restaurants == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unknown restaurant_id");
        }

        OrderDtos.Point drop = request.drop() != null ? request.drop() : savedLocation(customerId);
        BigDecimal total = request.items().stream()
                .map(i -> i.price().multiply(BigDecimal.valueOf(i.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, status, total, drop_lat, drop_lng)
                VALUES (?, ?, ?, 'PLACED', ?, ?, ?)""")
                .param(orderId).param(customerId).param(request.restaurantId())
                .param(total).param(drop.lat()).param(drop.lng())
                .update();
        for (OrderDtos.Item item : request.items()) {
            jdbc.sql("INSERT INTO order_items (order_id, name, quantity, price) VALUES (?, ?, ?, ?)")
                    .param(orderId).param(item.name()).param(item.quantity()).param(item.price())
                    .update();
        }
        jdbc.sql("INSERT INTO order_status_history (order_id, to_status, actor_id) VALUES (?, 'PLACED', ?)")
                .param(orderId).param(customerId).update();
        return load(orderId, false);
    }

    @Transactional(readOnly = true)
    OrderDtos.OrderView get(UUID orderId, UUID userId, String role) {
        OrderDtos.OrderView order = load(orderId, false);
        requireInvolved(order, userId, role);
        return order;
    }

    @Transactional
    OrderDtos.OrderView changeStatus(UUID orderId, UUID userId, String role, OrderStatus next) {
        // Row lock: two status changes for one order run one after the other.
        OrderDtos.OrderView order = load(orderId, true);
        requireInvolved(order, userId, role);

        if (!order.status().canMoveTo(next)) {
            throw new ApiException(HttpStatus.CONFLICT, "Cannot move from " + order.status() + " to " + next);
        }
        boolean allowed = switch (next) {
            case ACCEPTED, READY -> role.equals("RESTAURANT");
            case PICKED_UP, DELIVERED -> role.equals("RIDER");
            case CANCELLED -> role.equals("CUSTOMER") ? order.status() == OrderStatus.PLACED
                    : role.equals("RESTAURANT") || role.equals("ADMIN");
            case PLACED -> false;
        };
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You cannot make this change");
        }
        if (next == OrderStatus.ACCEPTED && !order.paymentStatus().equals("PAID")) {
            throw new ApiException(HttpStatus.CONFLICT, "Payment has not succeeded");
        }

        jdbc.sql("UPDATE orders SET status = ?, updated_at = now() WHERE id = ?")
                .param(next.name()).param(orderId).update();
        jdbc.sql("""
                INSERT INTO order_status_history (order_id, from_status, to_status, actor_id)
                VALUES (?, ?, ?, ?)""")
                .param(orderId).param(order.status().name()).param(next.name()).param(userId)
                .update();

        // Queued in this transaction, so READY and its job are saved together or not at all.
        if (next == OrderStatus.READY) {
            dispatchQueue.enqueue(orderId);
        } else if (next == OrderStatus.CANCELLED) {
            dispatchQueue.cancel(orderId);
        }

        // Free the rider's slot in the same transaction. Both states are final, so this runs once.
        if (order.riderId() != null && (next == OrderStatus.DELIVERED || next == OrderStatus.CANCELLED)) {
            jdbc.sql("UPDATE riders SET active_orders = active_orders - 1 WHERE user_id = ? AND active_orders > 0")
                    .param(order.riderId()).update();
        }
        return load(orderId, false);
    }

    private OrderDtos.OrderView replay(UUID customerId, String key, String hash) {
        record Stored(String hash, UUID orderId) {
        }
        Stored stored = jdbc.sql("""
                SELECT request_hash, order_id FROM idempotency_keys
                WHERE customer_id = ? AND idem_key = ?""")
                .param(customerId).param(key)
                .query((rs, n) -> new Stored(rs.getString("request_hash"), rs.getObject("order_id", UUID.class)))
                .single();
        if (!stored.hash().equals(hash)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "This Idempotency-Key was used with a different request");
        }
        return load(stored.orderId(), false);
    }

    private OrderDtos.Point savedLocation(UUID customerId) {
        return jdbc.sql("SELECT lat, lng FROM customers WHERE user_id = ? AND lat IS NOT NULL AND lng IS NOT NULL")
                .param(customerId)
                .query((rs, n) -> new OrderDtos.Point(rs.getDouble("lat"), rs.getDouble("lng")))
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Send drop: {lat, lng}"));
    }

    private OrderDtos.OrderView load(UUID orderId, boolean lock) {
        List<OrderDtos.Item> items = jdbc.sql(
                "SELECT name, quantity, price FROM order_items WHERE order_id = ? ORDER BY id")
                .param(orderId)
                .query((rs, n) -> new OrderDtos.Item(
                        rs.getString("name"), rs.getInt("quantity"), rs.getBigDecimal("price")))
                .list();
        return jdbc.sql("SELECT * FROM orders WHERE id = ?" + (lock ? " FOR UPDATE" : ""))
                .param(orderId)
                .query((rs, n) -> new OrderDtos.OrderView(
                        rs.getObject("id", UUID.class),
                        OrderStatus.valueOf(rs.getString("status")),
                        rs.getBigDecimal("total"),
                        rs.getString("payment_status"),
                        rs.getObject("customer_id", UUID.class),
                        rs.getObject("restaurant_id", UUID.class),
                        rs.getObject("rider_id", UUID.class),
                        rs.getDouble("drop_lat"),
                        rs.getDouble("drop_lng"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        items))
                .optional()
                .orElseThrow(OrderService::notFound);
    }

    /** Strangers get 404, so they cannot learn which order IDs exist. */
    private static void requireInvolved(OrderDtos.OrderView order, UUID userId, String role) {
        boolean involved = role.equals("ADMIN")
                || userId.equals(order.customerId())
                || userId.equals(order.restaurantId())
                || userId.equals(order.riderId());
        if (!involved) {
            throw notFound();
        }
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "Order not found");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
