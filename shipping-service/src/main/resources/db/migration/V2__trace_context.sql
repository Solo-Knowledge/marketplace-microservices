-- The trace of the order the parcel belongs to: {"traceparent":"..."}. The job moves the shipment later.
ALTER TABLE shipments ADD COLUMN trace_context VARCHAR(512);
