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
 * call from getting an answer (network, timeout, 5xx, open breaker) is reported as 503.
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
        } catch (RestClientException | CallNotPermittedException
                 | BulkheadFullException | OAuth2AuthorizationException ex) {
            log.warn("The inventory service could not be reached: {}", ex.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The flash sale could not be reached, try again");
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
