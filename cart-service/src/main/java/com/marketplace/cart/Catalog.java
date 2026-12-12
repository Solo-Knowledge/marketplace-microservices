package com.marketplace.cart;

import com.marketplace.cart.CatalogClient.Product;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/** Product details from the catalog. One read, no retry: the timeout is short and the caller degrades. */
@Component
class Catalog {

    // The catalog refuses more ids than this in one call.
    private static final int MAX_IDS = 100;

    private final CatalogClient client;

    Catalog(CatalogClient client) {
        this.client = client;
    }

    Map<UUID, Product> products(Collection<UUID> ids) {
        List<UUID> distinct = ids.stream().distinct().toList();
        Map<UUID, Product> found = new HashMap<>();
        try {
            for (int from = 0; from < distinct.size(); from += MAX_IDS) {
                List<UUID> chunk = distinct.subList(from, Math.min(from + MAX_IDS, distinct.size()));
                client.products(chunk).products().forEach(product -> found.put(product.productId(), product));
            }
        } catch (HttpClientErrorException ex) {
            throw ex;
        } catch (RestClientException | OAuth2AuthorizationException ex) {
            throw new CatalogUnavailableException(ex);
        }
        return found;
    }
}
