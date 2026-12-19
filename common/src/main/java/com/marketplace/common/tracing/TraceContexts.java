package com.marketplace.common.tracing;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Carries a trace across work that waits in a database: an outbox row, a payment attempt, a shipment, an order
 * waiting for its buyer. The stored form is the JSON object {@code {"traceparent":"00-…"}}; whether Debezium
 * reads that format from {@code tracingspancontext} is unverified, so check it before moving to CDC.
 * A missing or unreadable context never fails the work; it only leaves it untraced.
 */
public class TraceContexts {

    public static final String TRACEPARENT = "traceparent";

    private static final Logger log = LoggerFactory.getLogger(TraceContexts.class);

    private final Tracer tracer;
    private final Propagator propagator;
    private final JsonMapper jsonMapper;

    public TraceContexts(Tracer tracer, Propagator propagator, JsonMapper jsonMapper) {
        this.tracer = tracer;
        this.propagator = propagator;
        this.jsonMapper = jsonMapper;
    }

    /** @return the current context in its stored form, or {@code null} when nothing is being traced */
    public @Nullable String current() {
        Span span = tracer.currentSpan();
        String traceparent = span == null ? null : traceparent(span);
        return traceparent == null ? null : jsonMapper.writeValueAsString(Map.of(TRACEPARENT, traceparent));
    }

    /**
     * The context that keeps a long journey in one trace: the current one while it belongs to the trace that
     * {@code stored} started, else {@code stored} itself (a later click of the buyer is another request, with
     * another trace).
     */
    public @Nullable String continuing(@Nullable String stored) {
        String current = current();
        String journey = read(stored);
        if (journey == null || (current != null && traceId(journey).equals(traceId(read(current))))) {
            return current;
        }
        return stored;
    }

    /** Runs the work in a new span under the stored context, or just runs it when there is none. */
    public void continueIn(@Nullable String stored, String spanName, Runnable work) {
        Span span = startSpan(stored, spanName, null, null);
        if (span == null) {
            work.run();
            return;
        }
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            work.run();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    /**
     * @param kind {@code null} for work inside this service
     * @return a started span under the stored context, or {@code null} when there is none; the caller ends it
     */
    public @Nullable Span startSpan(@Nullable String stored, String name, Span.@Nullable Kind kind,
                                    @Nullable Instant startedAt) {
        String traceparent = read(stored);
        if (traceparent == null) {
            return null;
        }
        Span.Builder builder = propagator.extract(Map.of(TRACEPARENT, traceparent), Map::get).name(name);
        if (kind != null) {
            builder.kind(kind);
        }
        if (startedAt != null) {
            builder.startTimestamp(TimeUnit.SECONDS.toMicros(startedAt.getEpochSecond())
                    + startedAt.getNano() / 1_000, TimeUnit.MICROSECONDS);
        }
        return builder.start();
    }

    /** @return the W3C {@code traceparent} of the span, or {@code null} when tracing is off */
    public @Nullable String traceparent(Span span) {
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    /** Puts a tag on the current span, so the trace can be found by it. */
    public void tagCurrent(String key, String value) {
        Span span = tracer.currentSpan();
        if (span != null) {
            span.tag(key, value);
        }
    }

    private @Nullable String read(@Nullable String stored) {
        if (stored == null) {
            return null;
        }
        try {
            JsonNode value = jsonMapper.readTree(stored).path(TRACEPARENT);
            // version-traceid-parentid-flags
            return value.isString() && value.asString().split("-").length >= 4 ? value.asString() : null;
        } catch (JacksonException e) {
            log.debug("Ignoring an unreadable trace context: {}", stored);
            return null;
        }
    }

    private static String traceId(@Nullable String traceparent) {
        return traceparent == null ? "" : traceparent.split("-")[1];
    }
}
