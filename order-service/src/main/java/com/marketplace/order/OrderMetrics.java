package com.marketplace.order;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** What the saga is doing: orders changing state, orders waiting for another service, and how long a reservation takes. */
@Component
class OrderMetrics {

    private final MeterRegistry registry;
    private final Timer reservation;

    OrderMetrics(MeterRegistry registry, JdbcTemplate jdbc) {
        this.registry = registry;
        this.reservation = Timer.builder("marketplace.order.reservation")
                .description("From placing an order to its stock being reserved")
                .publishPercentileHistogram()
                .serviceLevelObjectives(Duration.ofSeconds(1))
                .minimumExpectedValue(Duration.ofMillis(10))
                .maximumExpectedValue(Duration.ofMinutes(5))
                .register(registry);
        // The two states in which an order waits for a service, not for a person.
        for (OrderStatus status : new OrderStatus[] {OrderStatus.PENDING, OrderStatus.PAYING}) {
            Gauge.builder("marketplace.orders.waiting", () -> jdbc.queryForObject(
                            "SELECT count(*) FROM orders WHERE status = '" + status + "'", Double.class))
                    .description("Orders waiting for inventory (PENDING) or payment (PAYING)")
                    .tag("status", status.name())
                    .register(registry);
        }
    }

    /** Counts the event once its transaction has committed; a rolled-back change never happened. */
    void published(Order order, String type) {
        Duration sincePlaced = Duration.between(order.getCreatedAt(), Instant.now());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                registry.counter("marketplace.order.events", "type", type).increment();
                if ("OrderReserved".equals(type)) {
                    reservation.record(sincePlaced);
                }
            }
        });
    }
}
