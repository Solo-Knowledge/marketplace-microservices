package com.marketplace.order.remote;

import com.marketplace.order.remote.CatalogDtos.Product;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reads the product details from the catalog service. The read is safe to repeat, so it is
 * retried; whatever stops them from getting an answer (network, timeout, 5xx, open breaker) is reported
 * as 503.
 */
@Component
public class Catalog {

    static final String TARGET = "catalog";
    // The catalog service refuses more ids than this in one call.
    private static final int MAX_IDS = 100;

    private static final Logger log = LoggerFactory.getLogger(Catalog.class);

    private final CatalogClient client;
    private final ResilientCalls calls;

    Catalog(CatalogClient client, ResilientCalls calls) {
        this.client = client;
        this.calls = calls;
    }

    public Map<UUID, Product> products(Collection<UUID> ids) {
        List<UUID> distinct = ids.stream().distinct().toList();
        Map<UUID, Product> found = new HashMap<>();
        for (int from = 0; from < distinct.size(); from += MAX_IDS) {
            List<UUID> chunk = distinct.subList(from, Math.min(from + MAX_IDS, distinct.size()));
            call(() -> client.products(chunk).products()).forEach(product -> found.put(product.productId(), product));
        }
        return found;
    }

    private <T> T call(Supplier<T> call) {
        try {
            return calls.retryable(TARGET, call);
        } catch (HttpClientErrorException ex) {
            throw ex;
        } catch (RestClientException | CallNotPermittedException
                 | BulkheadFullException | OAuth2AuthorizationException ex) {
            log.warn("The catalog could not be reached: {}", ex.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The product details could not be read, try again");
        }
    }
}
