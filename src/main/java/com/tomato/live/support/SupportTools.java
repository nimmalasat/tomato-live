package com.tomato.live.support;

import com.tomato.live.order.OrderReader;
import com.tomato.live.order.OrderTimeline;
import com.tomato.live.tracking.TrackingService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The tools take no arguments from the model: the server fixes the order ID after checking
 * ownership, so a prompt cannot reach someone else's order.
 */
@Component
class SupportTools {

    static final Map<String, String> DESCRIPTIONS = Map.of(
            "getOrderDetails", "Current status, payment state and delay reasons of this order",
            "getRiderLocation", "Last known location of the assigned rider",
            "getDeliveryETA", "Estimated seconds until delivery",
            "getOrderStatusHistory", "Every status change with its time");

    private final OrderReader orders;
    private final OrderTimeline timeline;
    private final TrackingService tracking;

    SupportTools(OrderReader orders, OrderTimeline timeline, TrackingService tracking) {
        this.orders = orders;
        this.timeline = timeline;
        this.tracking = tracking;
    }

    Object run(String name, UUID orderId) {
        return switch (name) {
            case "getOrderDetails" -> details(orderId);
            case "getRiderLocation" -> location(orderId);
            case "getDeliveryETA" -> eta(orderId);
            case "getOrderStatusHistory" -> timeline.history(orderId).stream()
                    .map(c -> Map.of("status", c.status(), "at", c.at().toString())).toList();
            default -> Map.of("error", "Unknown tool");
        };
    }

    Map<String, Object> details(UUID orderId) {
        OrderReader.Facts facts = orders.find(orderId).orElseThrow();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("status", facts.status());
        details.put("paid", timeline.times(orderId).paidAt() != null);
        details.put("rider_assigned", facts.riderId() != null);
        details.put("delay_reasons", delayReasons(orderId));
        return details;
    }

    Long etaSeconds(UUID orderId) {
        return tracking.live(orderId).map(TrackingService.Live::etaSeconds).orElse(null);
    }

    List<String> delayReasons(UUID orderId) {
        var history = timeline.history(orderId);
        var times = timeline.times(orderId);
        int prep = orders.find(orderId).orElseThrow().prepMinutes();
        return DelayClassifier.reasons(new DelayClassifier.Times(
                at(history, "PLACED"), times.paidAt(), at(history, "ACCEPTED"), at(history, "READY"),
                times.assignedAt(), at(history, "PICKED_UP"), at(history, "DELIVERED"),
                at(history, "CANCELLED")), prep, Instant.now());
    }

    private Map<String, Object> eta(UUID orderId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("eta_seconds", etaSeconds(orderId));
        return result;
    }

    private Map<String, Object> location(UUID orderId) {
        var live = tracking.live(orderId).orElseThrow();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("known", live.lat() != null);
        result.put("lat", live.lat());
        result.put("lng", live.lng());
        return result;
    }

    private static Instant at(List<OrderTimeline.Change> history, String status) {
        return history.stream().filter(c -> c.status().equals(status))
                .map(OrderTimeline.Change::at).findFirst().orElse(null);
    }
}
