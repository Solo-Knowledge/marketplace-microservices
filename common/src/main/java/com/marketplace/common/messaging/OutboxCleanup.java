package com.marketplace.common.messaging;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/** Deletes outbox rows that were sent long enough ago. */
public class OutboxCleanup {

    private final JdbcTemplate jdbc;
    private final Duration retention;

    public OutboxCleanup(JdbcTemplate jdbc, Duration retention) {
        this.jdbc = jdbc;
        this.retention = retention;
    }

    @Scheduled(fixedDelay = 1, timeUnit = java.util.concurrent.TimeUnit.HOURS, initialDelay = 1)
    void cleanup() {
        deleteSentBefore(Instant.now().minus(retention));
    }

    /** @return the number of deleted rows */
    public int deleteSentBefore(Instant cutoff) {
        return jdbc.update("DELETE FROM outbox WHERE sent_at IS NOT NULL AND sent_at < ?", Timestamp.from(cutoff));
    }
}
