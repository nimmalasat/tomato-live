package com.tomato.live.dispatch;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Job writes join the caller's transaction, which must hold the order's row lock. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class DispatchQueue {

    private final JdbcClient jdbc;

    DispatchQueue(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(UUID orderId) {
        jdbc.sql("INSERT INTO dispatch_jobs (order_id) VALUES (?) ON CONFLICT DO NOTHING")
                .param(orderId).update();
    }

    /** Stops dispatch: withdraws an open offer, frees its held slot and removes the job. */
    public void cancel(UUID orderId) {
        jdbc.sql("UPDATE offers SET status = 'CANCELLED' WHERE order_id = ? AND status = 'PENDING' RETURNING rider_id")
                .param(orderId)
                .query((rs, n) -> rs.getObject("rider_id", UUID.class))
                .list()
                .forEach(this::releaseHold);
        remove(orderId);
    }

    void releaseHold(UUID riderId) {
        jdbc.sql("UPDATE riders SET pending_offers = pending_offers - 1 WHERE user_id = ? AND pending_offers > 0")
                .param(riderId).update();
    }

    void remove(UUID orderId) {
        jdbc.sql("DELETE FROM dispatch_jobs WHERE order_id = ?").param(orderId).update();
    }
}
