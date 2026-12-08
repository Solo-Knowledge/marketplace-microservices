package com.marketplace.order.remote;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Wraps a remote call as {@code Retry(CircuitBreaker(Bulkhead(call)))}, with one breaker and one
 * bulkhead per target service. Instances and their settings come from {@code resilience4j.*} in
 * application.yml. With {@code marketplace.resilience.enabled=false} calls go straight through, which
 * levels 1 and 2 of the K5 measurements need.
 */
@Component
class ResilientCalls {

    static final String INVENTORY = "inventory";
    static final String PAYMENT = "payment";

    private final boolean enabled;
    private final CircuitBreakerRegistry breakers;
    private final BulkheadRegistry bulkheads;
    private final RetryRegistry retries;

    ResilientCalls(@Value("${marketplace.resilience.enabled:true}") boolean enabled,
            CircuitBreakerRegistry breakers, BulkheadRegistry bulkheads, RetryRegistry retries) {
        this.enabled = enabled;
        this.breakers = breakers;
        this.bulkheads = bulkheads;
        this.retries = retries;
    }

    /** For calls that are safe to repeat: retried on network errors, timeouts and 5xx. */
    <T> T retryable(String target, Supplier<T> call) {
        if (!enabled) {
            return call.get();
        }
        Retry retry = retries.retry(target);
        return Retry.decorateSupplier(retry, guarded(target, call)).get();
    }

    /** For calls that must not be repeated, such as a charge. */
    <T> T once(String target, Supplier<T> call) {
        if (!enabled) {
            return call.get();
        }
        return guarded(target, call).get();
    }

    private <T> Supplier<T> guarded(String target, Supplier<T> call) {
        CircuitBreaker breaker = breakers.circuitBreaker(target);
        Bulkhead bulkhead = bulkheads.bulkhead(target);
        return CircuitBreaker.decorateSupplier(breaker, Bulkhead.decorateSupplier(bulkhead, call));
    }
}
