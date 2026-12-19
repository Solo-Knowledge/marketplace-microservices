-- The trace that asked for the payment: {"traceparent":"..."}. The wallet is called later, by a job.
ALTER TABLE payment_attempts ADD COLUMN trace_context VARCHAR(512);

-- Read by the metrics at every export; settled attempts are not in it.
CREATE INDEX idx_attempts_open ON payment_attempts (status) WHERE status IN ('PENDING', 'NEEDS_REVIEW');
