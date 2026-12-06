-- The hourly cleanup filters completed rows by expiry. In-progress rows stay out of this index.
CREATE INDEX idempotency_record_expired_idx
    ON idempotency_record (expires_at)
    WHERE status = 'COMPLETED';
