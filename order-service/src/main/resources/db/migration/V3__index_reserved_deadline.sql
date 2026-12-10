-- The payment deadline job looks for RESERVED orders past their deadline every few seconds. Only those
-- rows are indexed, so the scan stays small however many finished orders the table keeps.
CREATE INDEX idx_orders_reserved_deadline ON orders (payment_deadline) WHERE status = 'RESERVED';
