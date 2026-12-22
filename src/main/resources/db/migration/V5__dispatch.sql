CREATE TABLE dispatch_jobs (
    order_id UUID PRIMARY KEY REFERENCES orders (id),
    run_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    round    INTEGER NOT NULL DEFAULT 1,
    attempts INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX dispatch_jobs_due ON dispatch_jobs (run_at);

CREATE TABLE offers (
    id         UUID PRIMARY KEY,
    order_id   UUID NOT NULL REFERENCES orders (id),
    rider_id   UUID NOT NULL REFERENCES riders (user_id),
    round      INTEGER NOT NULL,
    status     VARCHAR(20) NOT NULL CHECK (status IN ('PENDING','ACCEPTED','REJECTED','EXPIRED','CANCELLED')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (order_id, rider_id, round)
);
-- The database itself refuses a second open or accepted offer for an order.
CREATE UNIQUE INDEX offers_one_pending ON offers (order_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX offers_one_accepted ON offers (order_id) WHERE status = 'ACCEPTED';
CREATE INDEX offers_open_by_rider ON offers (rider_id) WHERE status = 'PENDING';

-- Orders that were already waiting before this migration still need a rider.
INSERT INTO dispatch_jobs (order_id) SELECT id FROM orders WHERE status = 'READY' AND rider_id IS NULL;
