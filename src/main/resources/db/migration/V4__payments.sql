CREATE TABLE payment_events (
    event_id    VARCHAR(200) PRIMARY KEY,
    order_id    UUID NOT NULL REFERENCES orders (id),
    type        VARCHAR(100) NOT NULL,
    amount      NUMERIC(12,2) NOT NULL,
    outcome     VARCHAR(30) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
