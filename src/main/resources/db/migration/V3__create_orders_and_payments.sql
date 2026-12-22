CREATE TABLE orders (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL REFERENCES users (id),
    restaurant_id UUID NOT NULL REFERENCES users (id),
    rider_id UUID REFERENCES users (id),
    status VARCHAR(32) NOT NULL CHECK (status IN (
        'PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED'
    )),
    payment_status VARCHAR(16) NOT NULL CHECK (payment_status IN ('UNPAID', 'PAID')),
    total NUMERIC(12, 2) NOT NULL CHECK (total >= 0),
    delivery_lat DOUBLE PRECISION NOT NULL CHECK (delivery_lat BETWEEN -90 AND 90),
    delivery_lng DOUBLE PRECISION NOT NULL CHECK (delivery_lng BETWEEN -180 AND 180),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX orders_customer_created_idx ON orders (customer_id, created_at DESC);
CREATE INDEX orders_restaurant_created_idx ON orders (restaurant_id, created_at DESC);
CREATE INDEX orders_rider_idx ON orders (rider_id) WHERE rider_id IS NOT NULL;

CREATE TABLE order_items (
    id BIGSERIAL PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    line_number INTEGER NOT NULL CHECK (line_number > 0),
    name VARCHAR(200) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0),
    UNIQUE (order_id, line_number)
);

CREATE TABLE order_status_history (
    id BIGSERIAL PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    "from" VARCHAR(32) NOT NULL,
    "to" VARCHAR(32) NOT NULL,
    actor_id UUID REFERENCES users (id),
    "at" TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX order_status_history_order_idx ON order_status_history (order_id, "at");

CREATE TABLE idempotency_keys (
    customer_id UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    "key" VARCHAR(255) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    order_id UUID UNIQUE REFERENCES orders (id),
    PRIMARY KEY (customer_id, "key")
);

CREATE TABLE payment_events (
    event_id VARCHAR(255) PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders (id),
    amount NUMERIC(12, 2) NOT NULL CHECK (amount >= 0),
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE outbox_events (
    id BIGSERIAL PRIMARY KEY,
    type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0)
);

CREATE INDEX outbox_events_unprocessed_idx ON outbox_events (id)
    WHERE processed_at IS NULL;
