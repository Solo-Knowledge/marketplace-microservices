package com.marketplace.cart;

import com.marketplace.cart.CartDtos.CartItemResponse;
import com.marketplace.cart.CartDtos.CartResponse;
import com.marketplace.cart.CartStore.StoredCart;
import com.marketplace.cart.CartStore.StoredLine;
import com.marketplace.cart.CatalogClient.Product;
import com.marketplace.common.error.NotFoundException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class CartService {

    private final CartStore store;
    private final Catalog catalog;

    CartService(CartStore store, Catalog catalog) {
        this.store = store;
        this.catalog = catalog;
    }

    CartResponse setQuantity(String buyerId, UUID productId, int quantity) {
        Map<UUID, Product> found;
        try {
            found = catalog.products(List.of(productId));
        } catch (CatalogUnavailableException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "The catalog is unavailable, try again", ex);
        }
        if (!found.containsKey(productId)) {
            throw new NotFoundException("Product", productId);
        }
        store.setQuantity(buyerId, productId, quantity);
        return view(buyerId);
    }

    /** Priced at what the catalog says now; if it cannot be read, the lines come without details. */
    CartResponse view(String buyerId) {
        StoredCart cart = store.read(buyerId);
        if (cart.lines().isEmpty()) {
            return new CartResponse(cart.version(), List.of(), BigDecimal.ZERO, false);
        }
        Map<UUID, Product> products;
        try {
            products = catalog.products(cart.lines().stream().map(StoredLine::productId).toList());
        } catch (CatalogUnavailableException ex) {
            return new CartResponse(cart.version(), cart.lines().stream().map(CartService::withoutDetails).toList(),
                    null, true);
        }
        List<CartItemResponse> items = cart.lines().stream()
                .map(line -> toResponse(line, products.get(line.productId())))
                .toList();
        BigDecimal total = items.stream().map(CartItemResponse::lineTotal)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new CartResponse(cart.version(), items, total, false);
    }

    void remove(String buyerId, UUID productId) {
        store.remove(buyerId, productId);
    }

    StoredCart stored(String buyerId) {
        return store.read(buyerId);
    }

    private static CartItemResponse withoutDetails(StoredLine line) {
        return new CartItemResponse(line.productId(), null, null, null, line.quantity(), null, true);
    }

    private static CartItemResponse toResponse(StoredLine line, Product product) {
        if (product == null) {
            return new CartItemResponse(line.productId(), null, null, null, line.quantity(), null, false);
        }
        return new CartItemResponse(line.productId(), product.shopId(), product.name(), product.price(),
                line.quantity(), product.price().multiply(BigDecimal.valueOf(line.quantity())), true);
    }
}
