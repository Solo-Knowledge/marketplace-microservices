package com.marketplace.common.messaging;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Enables idempotent consumers and error handling for listeners. Not a stereotype on purpose; services opt in with
 * {@code @Import(ConsumerConfiguration.class)}. The error handling itself lives in {@link KafkaErrorHandling}.
 */
@Import(KafkaErrorHandling.class)
public class ConsumerConfiguration {

    @Bean
    public IdempotentConsumer idempotentConsumer(JdbcTemplate jdbc, PlatformTransactionManager txManager,
                                                 JsonMapper jsonMapper) {
        return new IdempotentConsumer(jdbc, txManager, jsonMapper);
    }
}
