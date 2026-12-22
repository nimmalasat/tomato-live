package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.live.support.DelayClassifier;
import com.tomato.live.support.DelayClassifier.Times;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class DelayClassifierTest {

    private static final Instant T = Instant.parse("2026-01-01T10:00:00Z");

    private static Instant min(int minutes) {
        return T.plusSeconds(minutes * 60L);
    }

    @Test
    void noReasonWhenEverythingIsOnTime() {
        var times = new Times(T, min(1), min(2), min(15), min(16), min(20), min(35), null);
        assertThat(DelayClassifier.reasons(times, 15, min(60))).isEmpty();
    }

    @Test
    void namesTheSlowSteps() {
        var times = new Times(T, min(1), min(2), min(40), null, null, null, null);
        assertThat(DelayClassifier.reasons(times, 15, min(50)))
                .containsExactly("KITCHEN_SLOW", "NO_RIDER_AVAILABLE");
    }
}
