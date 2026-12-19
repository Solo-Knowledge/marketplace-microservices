-- The trace of the checkout that placed the order: {"traceparent":"..."}. Null for an untraced or older order.
ALTER TABLE orders ADD COLUMN trace_context VARCHAR(512);

-- Read by the metrics at every export; only orders waiting for another service are in it.
CREATE INDEX idx_orders_waiting ON orders (status) WHERE status IN ('PENDING', 'PAYING');
