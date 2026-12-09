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
