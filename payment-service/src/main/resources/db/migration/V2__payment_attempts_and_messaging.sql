DROP TABLE payments;

CREATE TABLE payment_attempts (
    id             UUID          PRIMARY KEY,               -- attemptId = merchantTxnId
    order_id       UUID          NOT NULL,
    buyer_id       VARCHAR(64)   NOT NULL,
    amount         NUMERIC(19,2) NOT NULL CONSTRAINT ck_attempt_amount CHECK (amount > 0),
    status         VARCHAR(16)   NOT NULL,                  -- PENDING | SUCCEEDED | FAILED
    failure_reason VARCHAR(64),
    tries          INT           NOT NULL DEFAULT 0,
    next_try_at    TIMESTAMPTZ   NOT NULL,
    created_at     TIMESTAMPTZ   NOT NULL,
    updated_at     TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_attempts_due ON payment_attempts (next_try_at) WHERE status = 'PENDING';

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
