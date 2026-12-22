package com.tomato.live.support;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Delay reasons come from rules on timestamps, never from the model. */
public final class DelayClassifier {

    /** Null means "has not happened". */
    public record Times(Instant placed, Instant paid, Instant accepted, Instant ready, Instant assigned,
            Instant pickedUp, Instant delivered, Instant cancelled) {
    }

    public static List<String> reasons(Times t, int prepMinutes, Instant now) {
        Instant end = t.cancelled() != null ? t.cancelled() : now;
        List<String> reasons = new ArrayList<>();
        if (longer(t.placed(), or(t.paid(), or(t.accepted(), end)), 5)) {
            reasons.add("PAYMENT_DELAY");
        }
        if (longer(t.paid(), or(t.accepted(), end), 5)) {
            reasons.add("RESTAURANT_ACCEPT_SLOW");
        }
        if (longer(t.accepted(), or(t.ready(), end), prepMinutes + 5)) {
            reasons.add("KITCHEN_SLOW");
        }
        if (longer(t.ready(), or(t.assigned(), or(t.pickedUp(), end)), 3)) {
            reasons.add("NO_RIDER_AVAILABLE");
        }
        if (longer(t.assigned(), or(t.pickedUp(), end), 10)
                || longer(t.pickedUp(), or(t.delivered(), end), 30)) {
            reasons.add("RIDER_SLOW");
        }
        return reasons;
    }

    private static Instant or(Instant value, Instant otherwise) {
        return value != null ? value : otherwise;
    }

    private static boolean longer(Instant from, Instant to, long minutes) {
        return from != null && Duration.between(from, to).compareTo(Duration.ofMinutes(minutes)) > 0;
    }

    private DelayClassifier() {
    }
}
