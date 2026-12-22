package com.tomato.live.order;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The only door the payment module uses into orders. Must run inside the caller's transaction. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class OrderPayments {

    public record Payable(BigDecimal total, String status, String paymentStatus) {
    }

    private final JdbcClient jdbc;

    OrderPayments(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the order row until the transaction ends. */
    public Optional<Payable> lock(UUID orderId) {
        return jdbc.sql("SELECT total, status, payment_status FROM orders WHERE id = ? FOR UPDATE")
                .param(orderId)
                .query((rs, n) -> new Payable(rs.getBigDecimal("total"), rs.getString("status"),
                        rs.getString("payment_status")))
                .optional();
    }

    public void markPaid(UUID orderId) {
        jdbc.sql("UPDATE orders SET payment_status = 'PAID', updated_at = now() WHERE id = ?")
                .param(orderId).update();
    }
}
