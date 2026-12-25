CREATE TABLE order_items (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    name VARCHAR(200) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    unit_price BIGINT NOT NULL CHECK (unit_price > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_order_items_order_id ON order_items(order_id);

CREATE TABLE delivery_batches (
    id UUID PRIMARY KEY,
    rider_id UUID NOT NULL REFERENCES actors(id),
    first_order_id UUID NOT NULL REFERENCES orders(id),
    second_order_id UUID NOT NULL REFERENCES orders(id),
    state VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' CHECK (state IN ('ACTIVE','COMPLETED','CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (first_order_id <> second_order_id),
    UNIQUE(first_order_id),
    UNIQUE(second_order_id)
);
