ALTER TABLE orders ADD COLUMN delivery_latitude DOUBLE PRECISION;
ALTER TABLE orders ADD COLUMN delivery_longitude DOUBLE PRECISION;
ALTER TABLE orders ADD CONSTRAINT chk_order_delivery_latitude
    CHECK (delivery_latitude IS NULL OR delivery_latitude BETWEEN -90 AND 90);
ALTER TABLE orders ADD CONSTRAINT chk_order_delivery_longitude
    CHECK (delivery_longitude IS NULL OR delivery_longitude BETWEEN -180 AND 180);

ALTER TABLE dispatch_offers ADD COLUMN second_order_id UUID REFERENCES orders (id);
CREATE UNIQUE INDEX idx_dispatch_pending_second_order ON dispatch_offers (second_order_id)
    WHERE state = 'PENDING' AND second_order_id IS NOT NULL;
