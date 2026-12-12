package com.marketplace.order.remote;

import com.marketplace.order.remote.CartDtos.CartView;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reads the buyer's cart from the cart service. The read is safe to repeat, so it is retried; whatever
 * stops it from getting an answer (network, timeout, 5xx, open breaker) is reported as 503.
 */
@Component
public class Carts {

    static final String TARGET = "cart";

    private static final Logger log = LoggerFactory.getLogger(Carts.class);

    private final CartClient client;
    private final ResilientCalls calls;

    Carts(CartClient client, ResilientCalls calls) {
        this.client = client;
        this.calls = calls;
    }

    public CartView cartOf(String buyerId) {
        try {
            return calls.retryable(TARGET, () -> client.cart(buyerId));
        } catch (HttpClientErrorException ex) {
            throw ex;
        } catch (RestClientException | CallNotPermittedException
                 | BulkheadFullException | OAuth2AuthorizationException ex) {
            log.warn("The cart service could not be reached: {}", ex.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The cart could not be read, try again");
        }
    }
}
