package com.marketplace.payment;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Attempts not settled yet: PENDING ones wait for the wallet, NEEDS_REVIEW ones for a person. */
@Component
class PaymentMetrics implements MeterBinder {

    private final JdbcTemplate jdbc;

    PaymentMetrics(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (String status : new String[] {PaymentAttempt.PENDING, PaymentAttempt.NEEDS_REVIEW}) {
            // A literal, not a bind parameter: a generic plan could not prove that idx_attempts_open covers it.
            String sql = "SELECT count(*) FROM payment_attempts WHERE status = '" + status + "'";
            Gauge.builder("marketplace.payments.open", () -> jdbc.queryForObject(sql, Double.class))
                    .description("Payment attempts waiting for the wallet (PENDING) or for review (NEEDS_REVIEW)")
                    .tag("status", status)
                    .register(registry);
        }
    }
}
