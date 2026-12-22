package com.tomato.live.tracking;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.location.LocationService;
import com.tomato.live.order.OrderReader;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Each instance checks its own subscribers once a second and sends what changed. State comes from
 * PostgreSQL and Redis, so it works with several instances and a reconnect loses nothing.
 */
@Service
public class TrackingService {

    private static final Logger log = LoggerFactory.getLogger(TrackingService.class);
    private static final Set<String> FINAL = Set.of("DELIVERED", "CANCELLED");

    private record State(String status, UUID riderId, EtaCalculator.Position rider, Long etaSeconds) {
    }

    private static final class Subscription {
        final SseEmitter emitter;
        final UUID orderId;
        State last;
        Instant lastSent = Instant.now();

        Subscription(SseEmitter emitter, UUID orderId, State last) {
            this.emitter = emitter;
            this.orderId = orderId;
            this.last = last;
        }
    }

    private final OrderReader orders;
    private final LocationService locations;
    private final Map<SseEmitter, Subscription> subscriptions = new ConcurrentHashMap<>();

    TrackingService(OrderReader orders, LocationService locations) {
        this.orders = orders;
        this.locations = locations;
    }

    public record Live(Double lat, Double lng, Long etaSeconds) {
    }

    /** Current position and ETA for other modules, which must check access themselves. */
    public Optional<Live> live(UUID orderId) {
        return orders.find(orderId).map(this::stateOf).map(s -> new Live(
                s.rider() == null ? null : s.rider().lat(),
                s.rider() == null ? null : s.rider().lng(),
                s.etaSeconds()));
    }

    SseEmitter subscribe(UUID orderId, UUID userId, String role) {
        OrderReader.Facts facts = orders.find(orderId)
                .filter(f -> role.equals("ADMIN") || userId.equals(f.customerId())
                        || userId.equals(f.restaurantId()) || userId.equals(f.riderId()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(30).toMillis());
        State state = stateOf(facts);
        try {
            Map<String, Object> snapshot = body(orderId);
            snapshot.put("status", state.status());
            snapshot.put("rider_id", state.riderId());
            snapshot.put("lat", state.rider() == null ? null : state.rider().lat());
            snapshot.put("lng", state.rider() == null ? null : state.rider().lng());
            snapshot.put("eta_seconds", state.etaSeconds());
            send(emitter, "snapshot", snapshot);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        if (FINAL.contains(state.status())) {
            emitter.complete();
            return emitter;
        }
        subscriptions.put(emitter, new Subscription(emitter, orderId, state));
        emitter.onCompletion(() -> subscriptions.remove(emitter));
        emitter.onTimeout(() -> subscriptions.remove(emitter));
        emitter.onError(e -> subscriptions.remove(emitter));
        return emitter;
    }

    @Scheduled(fixedDelay = 1000)
    void publishChanges() {
        for (Subscription subscription : subscriptions.values()) {
            try {
                publish(subscription);
            } catch (IOException | RuntimeException e) {
                log.debug("Dropping tracking connection for order {}", subscription.orderId, e);
                subscriptions.remove(subscription.emitter);
                subscription.emitter.completeWithError(e);
            }
        }
    }

    private void publish(Subscription s) throws IOException {
        State now = orders.find(s.orderId).map(this::stateOf).orElse(null);
        if (now == null) {
            return;
        }
        boolean sent = false;
        if (now.riderId() != null && !now.riderId().equals(s.last.riderId())) {
            Map<String, Object> body = body(s.orderId);
            body.put("rider_id", now.riderId());
            send(s.emitter, "rider_assigned", body);
            sent = true;
        }
        if (now.rider() != null && !now.rider().equals(s.last.rider())) {
            Map<String, Object> body = body(s.orderId);
            body.put("lat", now.rider().lat());
            body.put("lng", now.rider().lng());
            send(s.emitter, "location", body);
            sent = true;
        }
        if (!Objects.equals(now.etaSeconds(), s.last.etaSeconds())) {
            Map<String, Object> body = body(s.orderId);
            body.put("eta_seconds", now.etaSeconds());
            send(s.emitter, "eta", body);
            sent = true;
        }
        if (!now.status().equals(s.last.status())) {
            Map<String, Object> body = body(s.orderId);
            body.put("status", now.status());
            send(s.emitter, "status", body);
            sent = true;
        }
        s.last = now;
        if (sent) {
            s.lastSent = Instant.now();
        } else if (s.lastSent.isBefore(Instant.now().minusSeconds(15))) {
            s.emitter.send(SseEmitter.event().comment("keepalive"));
            s.lastSent = Instant.now();
        }
        if (FINAL.contains(now.status())) {
            subscriptions.remove(s.emitter);
            s.emitter.complete();
        }
    }

    private State stateOf(OrderReader.Facts f) {
        // A customer must not keep seeing the rider after delivery or cancellation.
        EtaCalculator.Position rider = f.riderId() == null || FINAL.contains(f.status()) ? null
                : locations.position(f.riderId())
                        .map(p -> new EtaCalculator.Position(p.lat(), p.lng()))
                        .orElse(null);
        long readyIn = 0;
        if (f.status().equals("PLACED")) {
            readyIn = f.prepMinutes() * 60L;
        } else if (f.status().equals("ACCEPTED") && f.acceptedAt() != null) {
            long cooking = Duration.between(f.acceptedAt(), Instant.now()).toSeconds();
            readyIn = Math.max(0, f.prepMinutes() * 60L - cooking);
        }
        Long eta = EtaCalculator.etaSeconds(f.status(), readyIn, rider,
                new EtaCalculator.Position(f.restaurantLat(), f.restaurantLng()),
                new EtaCalculator.Position(f.dropLat(), f.dropLng()));
        // Rounded so that a countdown does not produce an event every second.
        return new State(f.status(), f.riderId(), rider, eta == null ? null : Math.round(eta / 10.0) * 10);
    }

    private static Map<String, Object> body(UUID orderId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("order_id", orderId);
        return body;
    }

    private static void send(SseEmitter emitter, String name, Map<String, Object> body) throws IOException {
        emitter.send(SseEmitter.event().name(name).data(body, MediaType.APPLICATION_JSON));
    }
}
