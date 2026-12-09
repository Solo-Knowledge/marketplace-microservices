package com.marketplace.order.remote;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Wraps a remote call as {@code Retry(CircuitBreaker(Bulkhead(call)))}, with one breaker and one
 * bulkhead per target service. Instances and their settings come from {@code resilience4j.*} in
 * application.yml.
 */
@Component
class ResilientCalls {

    private final CircuitBreakerRegistry breakers;
    private final BulkheadRegistry bulkheads;
    private final RetryRegistry retries;

    ResilientCalls(CircuitBreakerRegistry breakers, BulkheadRegistry bulkheads, RetryRegistry retries) {
        this.breakers = breakers;
        this.bulkheads = bulkheads;
        this.retries = retries;
    }

    /** For calls that are safe to repeat: retried on network errors, timeouts and 5xx. */
    <T> T retryable(String target, Supplier<T> call) {
        CircuitBreaker breaker = breakers.circuitBreaker(target);
        Bulkhead bulkhead = bulkheads.bulkhead(target);
        Supplier<T> guarded = CircuitBreaker.decorateSupplier(breaker, Bulkhead.decorateSupplier(bulkhead, call));
        return Retry.decorateSupplier(retries.retry(target), guarded).get();
    }
}
