CREATE TABLE users (
    id            UUID PRIMARY KEY,
    email         VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(20)  NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE customers (
    user_id UUID PRIMARY KEY REFERENCES users (id),
    name    VARCHAR(100) NOT NULL,
    lat     DOUBLE PRECISION CHECK (lat BETWEEN -90 AND 90),
    lng     DOUBLE PRECISION CHECK (lng BETWEEN -180 AND 180)
);

CREATE TABLE restaurants (
    user_id      UUID PRIMARY KEY REFERENCES users (id),
    name         VARCHAR(100)     NOT NULL,
    lat          DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lng          DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180),
    prep_minutes INTEGER          NOT NULL CHECK (prep_minutes > 0)
);

CREATE TABLE riders (
    user_id        UUID PRIMARY KEY REFERENCES users (id),
    name           VARCHAR(100) NOT NULL,
    capacity       INTEGER NOT NULL CHECK (capacity > 0),
    active_orders  INTEGER NOT NULL DEFAULT 0 CHECK (active_orders >= 0),
    pending_offers INTEGER NOT NULL DEFAULT 0 CHECK (pending_offers >= 0),
    CHECK (active_orders + pending_offers <= capacity)
);
