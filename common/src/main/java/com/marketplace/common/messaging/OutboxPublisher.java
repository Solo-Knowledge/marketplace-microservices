package com.marketplace.common.messaging;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.marketplace.common.tracing.TraceContexts;
import io.micrometer.tracing.Span;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polls unsent outbox rows and sends them to Kafka in {@code seq} order. At-least-once: a row is marked sent only
 * after the broker acknowledged it, and sending stops at the first failure so per-key order is kept. Only the rows
 * before the first failure are marked sent; the rest of the batch is not sent at all.
 *
 * <p>A traced row gets a producer span that starts when the row was written, so the trace shows how long the message
 * waited here, and its {@code traceparent} travels in the Kafka header.
 */
public class OutboxPublisher {

    /** Advisory lock key that makes sure only one instance publishes at a time. */
    static final long OUTBOX_LOCK_KEY = 4_815_162_342L;

    private static final int BATCH_SIZE = 100;
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private record Row(UUID id, String topic, String key, String type, String payload,
                       @Nullable String traceContext, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate tx;
    private final TraceContexts traces;
    private final Duration ackTimeout;

    public OutboxPublisher(JdbcTemplate jdbc, KafkaTemplate<String, String> kafkaTemplate,
                           PlatformTransactionManager txManager, TraceContexts traces, Duration ackTimeout) {
        this.jdbc = jdbc;
        this.kafkaTemplate = kafkaTemplate;
        this.tx = new TransactionTemplate(txManager);
        this.traces = traces;
        this.ackTimeout = ackTimeout;
    }

    /**
     * The interval is {@code marketplace.outbox.poll-interval}, else the {@code OUTBOX_POLL_INTERVAL} variable
     * that Compose passes to every service, else 200 ms.
     *
     * @return the number of rows marked as sent
     */
    @Scheduled(fixedDelayString = "${marketplace.outbox.poll-interval:${OUTBOX_POLL_INTERVAL:200ms}}")
    public int publishBatch() {
        try {
            Integer sent = tx.execute(status -> doPublish());
            return sent == null ? 0 : sent;
        } catch (RuntimeException e) {
            log.warn("Outbox publish batch failed, will retry", e);
            return 0;
        }
    }

    private int doPublish() {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class,
                OUTBOX_LOCK_KEY))) {
            return 0;
        }
        List<Row> rows = jdbc.query(
                "SELECT id, aggregatetype, aggregateid, type, payload::text AS payload, tracingspancontext, "
                        + "created_at FROM outbox "
                        + "WHERE sent_at IS NULL ORDER BY seq LIMIT " + BATCH_SIZE,
                (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getString("aggregatetype"),
                        rs.getString("aggregateid"), rs.getString("type"), rs.getString("payload"),
                        rs.getString("tracingspancontext"), rs.getTimestamp("created_at").toInstant()));
        if (rows.isEmpty()) {
            return 0;
        }
        // Stop sending at the first failure: a later row must not overtake an earlier one, and while Kafka is
        // unreachable each send() can block for the producer's max.block.ms, so the rest would only add to it.
        List<Future<?>> futures = new ArrayList<>(rows.size());
        List<@Nullable Span> spans = new ArrayList<>(rows.size());
        for (Row row : rows) {
            ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.key(), row.payload());
            record.headers().add(MessageHeaderNames.MESSAGE_ID, row.id().toString().getBytes(StandardCharsets.UTF_8));
            record.headers().add(MessageHeaderNames.MESSAGE_TYPE, row.type().getBytes(StandardCharsets.UTF_8));
            Span span = startSpan(row);
            spans.add(span);
            String traceparent = span == null ? null : traces.traceparent(span);
            if (traceparent != null) {
                record.headers().add(TraceContexts.TRACEPARENT, traceparent.getBytes(StandardCharsets.UTF_8));
            }
            CompletableFuture<?> future;
            try {
                // Fails here, not in the future, when the producer rejects the record at once (no metadata
                // within max.block.ms, record too large).
                future = kafkaTemplate.send(record);
            } catch (RuntimeException e) {
                log.warn("Outbox row {} could not be sent, stopping this batch", row.id(), e);
                break;
            }
            futures.add(future);
            if (future.isCompletedExceptionally()) {
                break;
            }
        }
        List<UUID> sent = new ArrayList<>(futures.size());
        for (int i = 0; i < futures.size(); i++) {
            try {
                futures.get(i).get(ackTimeout.toMillis(), TimeUnit.MILLISECONDS);
                sent.add(rows.get(i).id());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("Interrupted while waiting for the ack of outbox row {}", rows.get(i).id());
                break;
            } catch (Exception e) {
                log.warn("Outbox row {} was not acknowledged, stopping this batch", rows.get(i).id(), e);
                break;
            }
        }
        // A row that was not acknowledged is sent again later and gets its span then.
        for (int i = 0; i < spans.size(); i++) {
            Span span = spans.get(i);
            if (span != null && i < sent.size()) {
                span.end();
            } else if (span != null) {
                span.abandon();
            }
        }
        if (!sent.isEmpty()) {
            jdbc.update(con -> {
                var ps = con.prepareStatement("UPDATE outbox SET sent_at = now() WHERE id = ANY (?)");
                ps.setArray(1, con.createArrayOf("uuid", sent.toArray()));
                return ps;
            });
        }
        return sent.size();
    }

    private @Nullable Span startSpan(Row row) {
        Span span = traces.startSpan(row.traceContext(), "outbox " + row.type(), Span.Kind.PRODUCER, row.createdAt());
        if (span != null) {
            span.tag("messaging.destination.name", row.topic()).tag("messaging.kafka.message.key", row.key());
        }
        return span;
    }
}
