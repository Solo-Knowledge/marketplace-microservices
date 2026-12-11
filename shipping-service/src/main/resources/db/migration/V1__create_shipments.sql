CREATE TABLE shipments (
    order_id      UUID        PRIMARY KEY,      -- one shipment per order: creating it is idempotent
    status        VARCHAR(16) NOT NULL,         -- SCHEDULED | IN_TRANSIT | DELIVERED
    tracking_code VARCHAR(32),
    dispatch_at   TIMESTAMPTZ NOT NULL,
    deliver_at    TIMESTAMPTZ,                  -- set when dispatched
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_shipments_due ON shipments (dispatch_at) WHERE status = 'SCHEDULED';
CREATE INDEX idx_shipments_delivery_due ON shipments (deliver_at) WHERE status = 'IN_TRANSIT';

CREATE TABLE outbox (
    id                 UUID         PRIMARY KEY,
    seq                BIGINT       GENERATED ALWAYS AS IDENTITY,
    aggregatetype      VARCHAR(100) NOT NULL,   -- topic
    aggregateid        VARCHAR(100) NOT NULL,   -- key
    type               VARCHAR(100) NOT NULL,
    payload            JSONB        NOT NULL,
    tracingspancontext VARCHAR(512),            -- phase 6
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at            TIMESTAMPTZ
);
CREATE INDEX idx_outbox_unsent ON outbox (seq) WHERE sent_at IS NULL;

CREATE TABLE processed_messages (
    message_id   UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
