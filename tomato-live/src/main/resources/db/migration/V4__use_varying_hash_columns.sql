ALTER TABLE idempotency_records
    ALTER COLUMN request_hash TYPE VARCHAR(64);

ALTER TABLE payment_events
    ALTER COLUMN payload_hash TYPE VARCHAR(64);
