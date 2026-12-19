package com.marketplace.common.messaging;

import java.time.Duration;

import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Error handling for Kafka listeners, without any JDBC: services that only consume (no
 * {@link IdempotentConsumer}) opt in with {@code @Import(KafkaErrorHandling.class)}. Spring Boot attaches the
 * {@link DefaultErrorHandler} bean to the listener container factory.
 *
 * <p>Failures are classified as: invalid message (dead-letter at once), transient (retry without limit, 1s doubling
 * up to 30s) and anything else (3 retries, then dead-letter).
 */
public class KafkaErrorHandling {

    private static final long OTHER_FAILURE_RETRIES = 3;
    private static final Duration TRANSIENT_MAX_INTERVAL = Duration.ofSeconds(30);

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(
            KafkaTemplate<String, String> kafkaOperations, ObjectProvider<MeterRegistry> meters,
            @Value("${marketplace.kafka.retry-interval:3s}") Duration retryInterval,
            @Value("${marketplace.kafka.transient-initial:1s}") Duration transientInitial) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaOperations,
                (record, e) -> {
                    meters.ifAvailable(registry -> registry.counter("marketplace.dead.letters", "topic", record.topic())
                            .increment());
                    return new TopicPartition(record.topic() + "-dlt", record.partition());
                });

        ExponentialBackOff transientBackOff = new ExponentialBackOff(transientInitial.toMillis(), 2.0);
        transientBackOff.setMaxInterval(TRANSIENT_MAX_INTERVAL.toMillis());
        // maxElapsedTime and maxAttempts default to unlimited.

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer,
                new FixedBackOff(retryInterval.toMillis(), OTHER_FAILURE_RETRIES));
        handler.addNotRetryableExceptions(InvalidMessageException.class);
        // A null result means "use the default back-off" (the fixed one above).
        handler.setBackOffFunction((record, ex) -> isTransient(ex) ? transientBackOff : null);
        return handler;
    }

    /** True if the exception or any of its causes is a transient failure that is worth retrying forever. */
    static boolean isTransient(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof TransientFailureException
                    || t instanceof TransientDataAccessException
                    || t instanceof DataAccessResourceFailureException
                    || t instanceof CannotCreateTransactionException
                    || t instanceof RecoverableDataAccessException) {
                return true;
            }
        }
        return false;
    }
}
