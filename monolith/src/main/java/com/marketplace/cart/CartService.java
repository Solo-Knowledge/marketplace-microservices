package com.marketplace.cart;

import com.marketplace.cart.CartDtos.CartItemResponse;
import com.marketplace.cart.CartDtos.CartResponse;
import com.marketplace.catalog.CatalogApi;
import com.marketplace.catalog.ProductSnapshot;
import com.marketplace.common.error.NotFoundException;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CartService implements CartApi {

    private final CartItemRepository items;
    private final CatalogApi catalog;

    CartService(CartItemRepository items, CatalogApi catalog) {
        this.items = items;
        this.catalog = catalog;
    }

    @Transactional
    CartResponse setQuantity(String buyerId, UUID productId, int quantity) {
        if (!catalog.findProducts(List.of(productId)).containsKey(productId)) {
            throw new NotFoundException("Product", productId);
        }
        items.upsert(buyerId, productId, quantity);
        return view(buyerId);
    }

    /** Priced at what the catalog says now, not at what it said when the item was added. */
    CartResponse view(String buyerId) {
        List<CartLine> lines = linesOf(buyerId);
        Map<UUID, ProductSnapshot> products = catalog.findProducts(
                lines.stream().map(CartLine::productId).toList());
        List<CartItemResponse> responses = lines.stream()
                .map(line -> toResponse(line, products.get(line.productId())))
                .toList();
        BigDecimal total = responses.stream().map(CartItemResponse::lineTotal)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new CartResponse(responses, total);
    }

    @Transactional
    void remove(String buyerId, UUID productId) {
        items.delete(buyerId, List.of(productId));
    }

    @Override
    public List<CartLine> linesOf(String buyerId) {
        return items.findByBuyer(buyerId).stream()
                .map(item -> new CartLine(item.getProductId(), item.getQuantity()))
                .toList();
    }

    @Override
    @Transactional
    public void removeProducts(String buyerId, Collection<UUID> productIds) {
        if (!productIds.isEmpty()) {
            items.delete(buyerId, productIds);
        }
    }

    private static CartItemResponse toResponse(CartLine line, ProductSnapshot product) {
        if (product == null) {
            return new CartItemResponse(line.productId(), null, null, null, line.quantity(), null, false);
        }
        return new CartItemResponse(line.productId(), product.shopId(), product.name(), product.price(),
                line.quantity(), product.price().multiply(BigDecimal.valueOf(line.quantity())), true);
    }
}
