package com.marketplace.common.messaging;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** Writes messages to the {@code outbox} table in the caller's transaction; {@link OutboxPublisher} ships them. */
public class Outbox {

    private final JdbcTemplate jdbc;
    private final JsonMapper jsonMapper;

    public Outbox(JdbcTemplate jdbc, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Appends a message for {@code topic} with the given Kafka key.
     *
     * @return the id of the new row, which is also the {@code message-id} header
     * @throws IllegalStateException when no real transaction is active
     */
    public UUID append(String topic, String key, String type, Object payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox.append requires an active transaction");
        }
        UUID id = UUID.randomUUID();
        String json = jsonMapper.writeValueAsString(payload);
        jdbc.update("INSERT INTO outbox (id, aggregatetype, aggregateid, type, payload) VALUES (?, ?, ?, ?, ?::jsonb)",
                id, topic, key, type, json);
        return id;
    }
}
