package com.tomato.live.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.live.common.error.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OfferService {

    record Offer(@JsonProperty("offer_id") UUID offerId, @JsonProperty("order_id") UUID orderId) {
    }

    private final JdbcClient jdbc;
    private final DispatchQueue queue;

    OfferService(JdbcClient jdbc, DispatchQueue queue) {
        this.jdbc = jdbc;
        this.queue = queue;
    }

    List<Offer> open(UUID riderId) {
        return jdbc.sql("""
                SELECT id, order_id FROM offers
                WHERE rider_id = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
                ORDER BY created_at""")
                .param(riderId)
                .query((rs, n) -> new Offer(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class)))
                .list();
    }

    /** Every step checks and changes in one statement; any failure rolls all of them back. */
    @Transactional
    Offer accept(UUID riderId, UUID offerId) {
        UUID orderId = lockOrderOf(riderId, offerId);
        String status = jdbc.sql("SELECT status FROM offers WHERE id = ?")
                .param(offerId).query(String.class).single();
        if (status.equals("ACCEPTED")) {
            return new Offer(offerId, orderId); // a network retry of a success
        }
        require(jdbc.sql("""
                UPDATE offers SET status = 'ACCEPTED'
                WHERE id = ? AND status = 'PENDING' AND expires_at > clock_timestamp()""")
                .param(offerId).update());
        require(jdbc.sql("""
                UPDATE orders SET rider_id = ?, assigned_at = now(), updated_at = now()
                WHERE id = ? AND rider_id IS NULL AND status = 'READY'""")
                .param(riderId).param(orderId).update());
        require(jdbc.sql("""
                UPDATE riders SET pending_offers = pending_offers - 1, active_orders = active_orders + 1
                WHERE user_id = ? AND pending_offers > 0""")
                .param(riderId).update());
        queue.remove(orderId);
        return new Offer(offerId, orderId);
    }

    @Transactional
    Offer reject(UUID riderId, UUID offerId) {
        UUID orderId = lockOrderOf(riderId, offerId);
        require(jdbc.sql("UPDATE offers SET status = 'REJECTED' WHERE id = ? AND status = 'PENDING'")
                .param(offerId).update());
        queue.releaseHold(riderId);
        jdbc.sql("UPDATE dispatch_jobs SET run_at = clock_timestamp() WHERE order_id = ?")
                .param(orderId).update();
        return new Offer(offerId, orderId);
    }

    private UUID lockOrderOf(UUID riderId, UUID offerId) {
        UUID orderId = jdbc.sql("SELECT order_id FROM offers WHERE id = ? AND rider_id = ?")
                .param(offerId).param(riderId)
                .query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Offer not found"));
        jdbc.sql("SELECT id FROM orders WHERE id = ? FOR UPDATE").param(orderId).query(UUID.class).single();
        return orderId;
    }

    private static void require(int changedRows) {
        if (changedRows != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "Offer is no longer open");
        }
    }
}
