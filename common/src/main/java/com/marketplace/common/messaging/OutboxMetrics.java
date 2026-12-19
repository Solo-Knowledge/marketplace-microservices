package com.marketplace.common.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * How many outbox rows wait for Kafka, and for how long the oldest has waited. Both use the partial index on
 * unsent rows, and run only when metrics are collected.
 */
class OutboxMetrics implements MeterBinder {

    private final JdbcTemplate jdbc;

    OutboxMetrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder("marketplace.outbox.unsent",
                        () -> query("SELECT count(*) FROM outbox WHERE sent_at IS NULL"))
                .description("Outbox rows not yet acknowledged by Kafka")
                .register(registry);
        Gauge.builder("marketplace.outbox.oldest.age",
                        () -> query("SELECT coalesce(extract(epoch FROM now() - (SELECT created_at FROM outbox "
                                + "WHERE sent_at IS NULL ORDER BY seq LIMIT 1)), 0)"))
                .description("Age of the oldest unsent outbox row")
                .baseUnit("seconds")
                .register(registry);
    }

    private Double query(String sql) {
        return jdbc.queryForObject(sql, Double.class);
    }
}
