package com.marketplace.cart;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface CartApi {

    /** In the order the products were first added. */
    List<CartLine> linesOf(String buyerId);

    void removeProducts(String buyerId, Collection<UUID> productIds);
}
