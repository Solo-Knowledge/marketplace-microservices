package com.marketplace.common.web;

import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Rejects sort properties a resource does not offer. Passing client input straight to
 * Spring Data fails in several different ways, some of which surface as a 500.
 */
public final class SortAllowList {

    private SortAllowList() {
    }

    public static void check(Pageable pageable, Set<String> allowed) {
        for (Sort.Order order : pageable.getSort()) {
            if (!allowed.contains(order.getProperty())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Unknown sort property: " + order.getProperty());
            }
        }
    }
}
