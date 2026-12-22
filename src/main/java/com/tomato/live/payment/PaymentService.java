package com.tomato.live.payment;

import com.tomato.live.common.error.ApiException;
import com.tomato.live.order.OrderPayments;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final JdbcClient jdbc;
    private final OrderPayments orders;

    PaymentService(JdbcClient jdbc, OrderPayments orders) {
        this.jdbc = jdbc;
        this.orders = orders;
    }

    /** The event record and the order update commit together, or not at all. */
    @Transactional
    String process(PaymentEvent event) {
        var order = orders.lock(event.data().orderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

        boolean succeeded = event.type().equals("payment.succeeded");
        String outcome;
        if (!succeeded) {
            outcome = "IGNORED";
        } else if (order.total().compareTo(event.data().amount()) != 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Amount does not match the order total");
        } else if (order.status().equals("CANCELLED")) {
            outcome = "REFUND_NEEDED";
        } else if (order.paymentStatus().equals("PAID")) {
            outcome = "ALREADY_PAID";
        } else {
            outcome = "PAID";
        }

        int inserted = jdbc.sql("""
                INSERT INTO payment_events (event_id, order_id, type, amount, outcome)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                .param(event.id()).param(event.data().orderId()).param(event.type())
                .param(event.data().amount()).param(outcome)
                .update();
        if (inserted == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "Event already processed");
        }
        if (outcome.equals("PAID")) {
            orders.markPaid(event.data().orderId());
        }
        log.info("Payment event {} for order {}: {}", event.id(), event.data().orderId(), outcome);
        return outcome;
    }
}
