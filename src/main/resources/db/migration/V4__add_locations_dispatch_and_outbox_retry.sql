ALTER TABLE outbox_events
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE INDEX outbox_events_retry_idx ON outbox_events (next_attempt_at, id)
    WHERE processed_at IS NULL;

CREATE TABLE rider_locations (
    rider_id UUID PRIMARY KEY REFERENCES riders (id) ON DELETE CASCADE,
    lat DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lng DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    online BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE INDEX rider_locations_online_position_idx ON rider_locations (online, lat, lng);

CREATE TABLE dispatch_offers (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    rider_id UUID NOT NULL REFERENCES riders (id) ON DELETE CASCADE,
    status VARCHAR(16) NOT NULL CHECK (status IN (
        'PENDING', 'ACCEPTED', 'EXPIRED', 'REJECTED', 'CANCELLED'
    )),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    responded_at TIMESTAMPTZ,
    UNIQUE (order_id, rider_id)
);

CREATE UNIQUE INDEX dispatch_offers_one_live_per_order_idx
    ON dispatch_offers (order_id)
    WHERE status IN ('PENDING', 'ACCEPTED');

CREATE INDEX dispatch_offers_pending_expiry_idx
    ON dispatch_offers (expires_at, id)
    WHERE status = 'PENDING';

CREATE INDEX dispatch_offers_rider_pending_idx
    ON dispatch_offers (rider_id, expires_at)
    WHERE status = 'PENDING';
