package com.tomato.live.payment;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.UUID;

record PaymentEvent(String id, String type, Data data) {

    record Data(@JsonProperty("order_id") UUID orderId, BigDecimal amount) {
    }
}
