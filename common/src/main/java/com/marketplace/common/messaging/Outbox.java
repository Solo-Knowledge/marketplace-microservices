package com.marketplace.common.messaging;

import java.util.UUID;

import com.marketplace.common.tracing.TraceContexts;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** Writes messages to the {@code outbox} table in the caller's transaction; {@link OutboxPublisher} ships them. */
public class Outbox {

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;
    private final TraceContexts traces;

    public Outbox(JdbcTemplate jdbc, JsonMapper jsonMapper, TraceContexts traces) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
        this.traces = traces;
    }

    /**
     * Appends a message for {@code topic} with the given Kafka key.
     *
     * @return the id of the new row, which is also the {@code message-id} header
     * @throws IllegalStateException when no real transaction is active
     */
    public UUID append(String topic, String key, String type, Object payload) {
        return append(topic, key, type, payload, traces.current());
    }

    /**
     * The same, for a message that belongs to another trace than the current one.
     *
     * @param traceContext a context from {@link TraceContexts}, or {@code null} for an untraced message
     */
    public UUID append(String topic, String key, String type, Object payload, @Nullable String traceContext) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox.append requires an active transaction");
        }
        UUID id = UUID.randomUUID();
        String json = jsonMapper.writeValueAsString(payload);
        jdbc.update("INSERT INTO outbox (id, aggregatetype, aggregateid, type, payload, tracingspancontext) "
                        + "VALUES (?, ?, ?, ?, ?::jsonb, ?)",
                id, topic, key, type, json, traceContext);
        return id;
    }
}
