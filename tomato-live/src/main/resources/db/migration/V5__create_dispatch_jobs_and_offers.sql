CREATE TABLE dispatch_jobs (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES orders (id),
    state VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'OFFERED', 'ASSIGNED', 'RETRY')),
    attempt INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_dispatch_jobs_due ON dispatch_jobs (next_attempt_at, created_at)
    WHERE state IN ('PENDING', 'RETRY');

CREATE TABLE dispatch_offers (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders (id),
    rider_id UUID NOT NULL REFERENCES actors (id),
    state VARCHAR(20) NOT NULL CHECK (state IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'DECLINED')),
    offered_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX idx_dispatch_one_pending_offer_per_order ON dispatch_offers (order_id)
    WHERE state = 'PENDING';
CREATE INDEX idx_dispatch_rider_offers ON dispatch_offers (rider_id, state, offered_at DESC);
