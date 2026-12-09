-- Message ids the Kafka listeners have already handled (see IdempotentConsumer in common).
CREATE TABLE processed_messages (
    message_id   UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
