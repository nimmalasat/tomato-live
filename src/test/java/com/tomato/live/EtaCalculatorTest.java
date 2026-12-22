package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.live.tracking.EtaCalculator;
import com.tomato.live.tracking.EtaCalculator.Position;
import org.junit.jupiter.api.Test;

class EtaCalculatorTest {

    private static final Position RESTAURANT = new Position(12.9716, 77.5946);
    private static final Position DROP = new Position(13.0016, 77.5946); // about 3.3 km north

    @Test
    void getsSmallerAsTheRiderApproaches() {
        long far = EtaCalculator.etaSeconds("PICKED_UP", 0, RESTAURANT, RESTAURANT, DROP);
        long near = EtaCalculator.etaSeconds("PICKED_UP", 0, new Position(12.9996, 77.5946), RESTAURANT, DROP);
        assertThat(far).isBetween(700L, 860L);
        assertThat(near).isLessThan(far);
    }

    @Test
    void includesCookingTimeAndEndsWithDelivery() {
        long ready = EtaCalculator.etaSeconds("READY", 0, null, RESTAURANT, DROP);
        long cooking = EtaCalculator.etaSeconds("ACCEPTED", 600, null, RESTAURANT, DROP);
        assertThat(cooking - ready).isEqualTo(600);
        assertThat(EtaCalculator.etaSeconds("DELIVERED", 0, null, RESTAURANT, DROP)).isNull();
    }
}
