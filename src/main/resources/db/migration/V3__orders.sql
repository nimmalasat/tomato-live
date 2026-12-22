CREATE TABLE orders (
    id             UUID PRIMARY KEY,
    customer_id    UUID NOT NULL REFERENCES customers (user_id),
    restaurant_id  UUID NOT NULL REFERENCES restaurants (user_id),
    rider_id       UUID REFERENCES riders (user_id),
    status         VARCHAR(20) NOT NULL CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
    payment_status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (payment_status IN ('PENDING','PAID')),
    total          NUMERIC(12,2) NOT NULL CHECK (total > 0),
    drop_lat       DOUBLE PRECISION NOT NULL,
    drop_lng       DOUBLE PRECISION NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE order_items (
    id       BIGSERIAL PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders (id),
    name     VARCHAR(100) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    price    NUMERIC(10,2) NOT NULL CHECK (price > 0)
);
CREATE INDEX order_items_order ON order_items (order_id);

CREATE TABLE order_status_history (
    id          BIGSERIAL PRIMARY KEY,
    order_id    UUID NOT NULL REFERENCES orders (id),
    from_status VARCHAR(20),
    to_status   VARCHAR(20) NOT NULL,
    actor_id    UUID NOT NULL,
    at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX order_history_order ON order_status_history (order_id);

-- The key is claimed before the order row is written, hence the deferred foreign key.
CREATE TABLE idempotency_keys (
    customer_id  UUID NOT NULL,
    idem_key     VARCHAR(200) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    order_id     UUID NOT NULL REFERENCES orders (id) DEFERRABLE INITIALLY DEFERRED,
    PRIMARY KEY (customer_id, idem_key)
);
