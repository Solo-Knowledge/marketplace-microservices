package com.marketplace.common.messaging;

import java.time.Duration;

import com.marketplace.common.tracing.TraceContexts;
import com.marketplace.common.tracing.TracingConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Enables the transactional outbox. Not a stereotype on purpose: every app scans {@code com.marketplace.common},
 * and the catalog service has no {@code outbox} table. Services opt in with {@code @Import(OutboxConfiguration.class)}.
 */
@EnableScheduling
@Import(TracingConfiguration.class)
public class OutboxConfiguration {

    @Bean
    public Outbox outbox(JdbcTemplate jdbc, JsonMapper jsonMapper, TraceContexts traces) {
        return new Outbox(jdbc, jsonMapper, traces);
    }

    @Bean
    public OutboxPublisher outboxPublisher(JdbcTemplate jdbc, KafkaTemplate<String, String> kafkaTemplate,
                                           PlatformTransactionManager txManager, TraceContexts traces,
                                           @Value("${marketplace.outbox.ack-timeout:10s}") Duration ackTimeout) {
        return new OutboxPublisher(jdbc, kafkaTemplate, txManager, traces, ackTimeout);
    }

    @Bean
    OutboxMetrics outboxMetrics(JdbcTemplate jdbc) {
        return new OutboxMetrics(jdbc);
    }

    @Bean
    public OutboxCleanup outboxCleanup(JdbcTemplate jdbc,
                                       @Value("${marketplace.outbox.retention:24h}") Duration retention) {
        return new OutboxCleanup(jdbc, retention);
    }
}
