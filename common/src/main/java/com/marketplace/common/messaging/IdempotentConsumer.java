package com.marketplace.common.messaging;

import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the work for a message at most once per message id: the id is recorded in {@code processed_messages}
 * in the same transaction as the work, so a failed run leaves no mark behind.
 */
public class IdempotentConsumer {

    private static final Logger log = LoggerFactory.getLogger(IdempotentConsumer.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper jsonMapper;

    public IdempotentConsumer(JdbcTemplate jdbc, PlatformTransactionManager txManager, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.jsonMapper = jsonMapper;
    }

    /**
     * @return {@code true} if the work ran and committed, {@code false} if the message was already processed
     */
    public boolean process(InboundMessage message, Consumer<InboundMessage> work) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            int inserted = jdbc.update(
                    "INSERT INTO processed_messages (message_id) VALUES (?) ON CONFLICT DO NOTHING", message.id());
            if (inserted == 0) {
                log.debug("Message {} ({}) was already processed, skipping", message.id(), message.type());
                return false;
            }
            work.accept(message);
            return true;
        }));
    }

    /** @throws InvalidMessageException if the payload is not valid JSON for the type */
    public <T> T read(InboundMessage message, Class<T> type) {
        try {
            return jsonMapper.readValue(message.payload(), type);
        } catch (JacksonException e) {
            throw new InvalidMessageException("Cannot read " + message.type() + " " + message.id() + " as "
                    + type.getSimpleName(), e);
        }
    }
}
