package com.tomato.live.dispatch;

import com.tomato.live.location.LocationService;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Each transaction locks one order first and changes at most one rider, which avoids deadlocks
 * between workers, accepts and cancellations.
 */
@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

    private final JdbcClient jdbc;
    private final DispatchQueue queue;
    private final LocationService locations;
    private final int offerSeconds;
    private final double radiusKm;

    DispatchService(JdbcClient jdbc, DispatchQueue queue, LocationService locations,
            @Value("${app.dispatch.offer-seconds}") int offerSeconds,
            @Value("${app.dispatch.radius-km}") double radiusKm) {
        this.jdbc = jdbc;
        this.queue = queue;
        this.locations = locations;
        this.offerSeconds = offerSeconds;
        this.radiusKm = radiusKm;
    }

    private record Order(String status, UUID riderId, double lat, double lng) {
    }

    private record Job(int round, int attempts) {
    }

    private record Pending(UUID id, UUID riderId, boolean expired) {
    }

    /** Handles one due job. Returns false when there is nothing to do. */
    @Transactional
    public boolean processNext() {
        // Lock the order, not the job. Other workers skip it instead of waiting.
        UUID orderId = jdbc.sql("""
                SELECT o.id FROM dispatch_jobs j JOIN orders o ON o.id = j.order_id
                WHERE j.run_at <= clock_timestamp()
                ORDER BY j.run_at LIMIT 1
                FOR UPDATE OF o SKIP LOCKED""")
                .query(UUID.class).optional().orElse(null);
        if (orderId == null) {
            return false;
        }
        // Read the job again now that we hold the lock: another worker may have just handled it.
        Job job = jdbc.sql("""
                SELECT round, attempts FROM dispatch_jobs
                WHERE order_id = ? AND run_at <= clock_timestamp()""")
                .param(orderId)
                .query((rs, n) -> new Job(rs.getInt("round"), rs.getInt("attempts")))
                .optional().orElse(null);
        if (job == null) {
            return true;
        }
        Order order = jdbc.sql("""
                SELECT o.status, o.rider_id, r.lat, r.lng
                FROM orders o JOIN restaurants r ON r.user_id = o.restaurant_id WHERE o.id = ?""")
                .param(orderId)
                .query((rs, n) -> new Order(rs.getString("status"), rs.getObject("rider_id", UUID.class),
                        rs.getDouble("lat"), rs.getDouble("lng")))
                .single();
        if (!order.status().equals("READY") || order.riderId() != null) {
            queue.cancel(orderId);
            return true;
        }

        Pending pending = jdbc.sql("""
                SELECT id, rider_id, expires_at <= clock_timestamp() AS expired
                FROM offers WHERE order_id = ? AND status = 'PENDING'""")
                .param(orderId)
                .query((rs, n) -> new Pending(rs.getObject("id", UUID.class),
                        rs.getObject("rider_id", UUID.class), rs.getBoolean("expired")))
                .optional().orElse(null);
        if (pending != null) {
            if (pending.expired()) {
                jdbc.sql("UPDATE offers SET status = 'EXPIRED' WHERE id = ?").param(pending.id()).update();
                queue.releaseHold(pending.riderId());
                // The job stays due; the next pass makes the new offer in a fresh transaction.
            } else {
                runAtExpiry(orderId, pending.id());
            }
            return true;
        }
        offerToNearest(orderId, order, job);
        return true;
    }

    private void offerToNearest(UUID orderId, Order order, Job job) {
        Set<UUID> tried = new HashSet<>(jdbc.sql("SELECT rider_id FROM offers WHERE order_id = ? AND round = ?")
                .param(orderId).param(job.round())
                .query((rs, n) -> rs.getObject("rider_id", UUID.class))
                .list());
        for (var rider : locations.nearest(order.lat(), order.lng(), radiusKm, 1000)) {
            if (tried.contains(rider.riderId())) {
                continue;
            }
            int held = jdbc.sql("""
                    UPDATE riders SET pending_offers = pending_offers + 1
                    WHERE user_id = ? AND active_orders + pending_offers < capacity""")
                    .param(rider.riderId()).update();
            if (held == 1) {
                UUID offerId = UUID.randomUUID();
                jdbc.sql("""
                        INSERT INTO offers (id, order_id, rider_id, round, status, expires_at)
                        VALUES (?, ?, ?, ?, 'PENDING', clock_timestamp() + make_interval(secs => ?))""")
                        .param(offerId).param(orderId).param(rider.riderId()).param(job.round())
                        .param(offerSeconds)
                        .update();
                runAtExpiry(orderId, offerId);
                return;
            }
        }
        // Nobody can take it now: retry soon. Start a new round if some riders were already asked.
        int attempts = job.attempts() + 1;
        jdbc.sql("""
                UPDATE dispatch_jobs SET attempts = ?, round = ?,
                       run_at = clock_timestamp() + make_interval(secs => ?) WHERE order_id = ?""")
                .param(attempts).param(tried.isEmpty() ? job.round() : job.round() + 1)
                .param(Math.min(2 * attempts, 10)).param(orderId)
                .update();
        if (attempts % 10 == 0) {
            log.warn("Order {} still has no rider after {} attempts", orderId, attempts);
        }
    }

    private void runAtExpiry(UUID orderId, UUID offerId) {
        jdbc.sql("""
                UPDATE dispatch_jobs SET attempts = 0,
                       run_at = (SELECT expires_at FROM offers WHERE id = ?) WHERE order_id = ?""")
                .param(offerId).param(orderId).update();
    }
}
