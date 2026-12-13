package com.marketplace.order.remote;

import com.marketplace.common.error.ConflictException;
import com.marketplace.common.error.NotFoundException;
import com.marketplace.order.remote.InventoryDtos.Claim;
import com.marketplace.order.remote.InventoryDtos.ClaimRequest;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Claims flash sale slots from the inventory service. A claim is idempotent per buyer (the same buyer claiming
 * again gets the same slot), so it is retried. Inventory's refusals keep their {@code code}; whatever stops the
 * call from getting an answer (network, timeout, 5xx, open breaker) is reported as 503, and as
 * {@link ClaimUnknownException} when the request may have reached inventory and taken a slot.
 */
@Component
public class Inventory {

    static final String TARGET = "inventory";

    private static final Logger log = LoggerFactory.getLogger(Inventory.class);

    private final InventoryClient client;
    private final ResilientCalls calls;

    Inventory(InventoryClient client, ResilientCalls calls) {
        this.client = client;
        this.calls = calls;
    }

    /** 503, after a request that may have reached inventory: the slot may be taken, so give it back. */
    public static final class ClaimUnknownException extends ResponseStatusException {
        ClaimUnknownException() {
            super(HttpStatus.SERVICE_UNAVAILABLE, UNREACHABLE);
        }
    }

    private static final String UNREACHABLE = "The flash sale could not be reached, try again";

    public Claim claim(UUID saleId, String buyerId) {
        try {
            return calls.retryable(TARGET, () -> client.claim(saleId, new ClaimRequest(buyerId)));
        } catch (HttpClientErrorException.Conflict ex) {
            ProblemDetail problem = problemOf(ex);
            String detail = problem != null && problem.getDetail() != null ? problem.getDetail()
                    : "The flash sale refused the claim";
            Object code = problem == null || problem.getProperties() == null ? null
                    : problem.getProperties().get("code");
            throw new ConflictException(detail, code == null ? null : code.toString());
        } catch (HttpClientErrorException.NotFound ex) {
            throw new NotFoundException("Flash sale", saleId);
        } catch (RestClientException ex) {
            log.warn("The inventory service did not answer the claim: {}", ex.toString());
            throw new ClaimUnknownException();
        } catch (CallNotPermittedException | BulkheadFullException | OAuth2AuthorizationException ex) {
            // Nothing was sent: no slot was taken.
            log.warn("The inventory service could not be reached: {}", ex.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, UNREACHABLE);
        }
    }

    /**
     * Gives the buyer's slot back after Buy now failed without an order. Best effort: if inventory does not answer,
     * the claim lease returns the slot a little later.
     */
    public void release(UUID saleId, String buyerId) {
        try {
            calls.retryable(TARGET, () -> {
                client.release(saleId, buyerId);
                return null;
            });
        } catch (RuntimeException ex) {
            log.warn("Could not give back the slot of buyer {} in flash sale {}; the claim lease will: {}",
                    buyerId, saleId, ex.toString());
        }
    }

    private static @Nullable ProblemDetail problemOf(HttpClientErrorException ex) {
        try {
            return ex.getResponseBodyAs(ProblemDetail.class);
        } catch (RuntimeException unreadable) {
            log.warn("Inventory's 409 has no readable problem detail: {}", unreadable.toString());
            return null;
        }
    }
}
