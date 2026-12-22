CREATE TABLE actors (
    id UUID PRIMARY KEY,
    role VARCHAR(20) NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    capacity INTEGER NOT NULL DEFAULT 0 CHECK (capacity >= 0),
    active_load INTEGER NOT NULL DEFAULT 0 CHECK (active_load >= 0 AND active_load <= capacity),
    latitude DOUBLE PRECISION,
    longitude DOUBLE PRECISION,
    last_seen_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_actors_role_enabled ON actors (role, enabled);
CREATE INDEX idx_actors_rider_location_time ON actors (last_seen_at)
    WHERE role = 'RIDER' AND enabled = TRUE;
