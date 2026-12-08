package com.marketplace.order;

import com.marketplace.cart.CartApi;
import com.marketplace.cart.CartLine;
import com.marketplace.catalog.CatalogApi;
import com.marketplace.catalog.ProductSnapshot;
import com.marketplace.common.error.UnprocessableException;
import com.marketplace.order.OrderDtos.CheckoutOrder;
import com.marketplace.order.OrderDtos.CheckoutResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

/**
 * Turns a cart into one independent order per shop. Deliberately not {@code @Transactional}: each
 * order commits or rolls back on its own.
 */
@Service
class CheckoutService {

    // One try and three retries.
    private static final int MAX_ATTEMPTS = 4;

    private final CartApi cart;
    private final CatalogApi catalog;
    private final OrderPlacer placer;

    CheckoutService(CartApi cart, CatalogApi catalog, OrderPlacer placer) {
        this.cart = cart;
        this.catalog = catalog;
        this.placer = placer;
    }

    CheckoutResponse checkout(String buyerId) {
        List<CartLine> cartLines = cart.linesOf(buyerId);
        if (cartLines.isEmpty()) {
            throw new UnprocessableException("Cart is empty");
        }
        Map<UUID, ProductSnapshot> products = catalog.findProducts(
                cartLines.stream().map(CartLine::productId).toList());
        requireAllExist(cartLines, products);

        Map<UUID, List<CartLine>> linesByShop = cartLines.stream().collect(Collectors.groupingBy(
                line -> products.get(line.productId()).shopId(), LinkedHashMap::new, Collectors.toList()));

        UUID checkoutId = UUID.randomUUID();
        List<CheckoutOrder> placed = new ArrayList<>();
        linesByShop.forEach((shopId, shopLines) -> {
            // A fresh list per attempt: lines are entities and must not be reused after a rollback.
            Supplier<List<OrderLine>> lines = () -> shopLines.stream()
                    .map(line -> toOrderLine(line, products.get(line.productId())))
                    .toList();
            Order order = placeWithRetry(checkoutId, buyerId, shopId, lines);
            // Right away, not after the loop: if a later shop fails unexpectedly, what is already paid
            // for must not stay in the cart to be bought again. Cancelled lines stay for a retry.
            if (order.getStatus() == OrderStatus.PAID) {
                cart.removeProducts(buyerId, shopLines.stream().map(CartLine::productId).toList());
            }
            placed.add(CheckoutOrder.from(order));
        });
        return new CheckoutResponse(checkoutId, placed);
    }

    private Order placeWithRetry(UUID checkoutId, String buyerId, UUID shopId, Supplier<List<OrderLine>> lines) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return placer.place(checkoutId, buyerId, shopId, lines.get());
            } catch (OptimisticLockingFailureException ex) {
                // The transaction rolled back as a whole; read the stock again and start over.
            }
        }
        return placer.recordContention(checkoutId, buyerId, shopId, lines.get());
    }

    private static void requireAllExist(List<CartLine> lines, Map<UUID, ProductSnapshot> products) {
        String missing = lines.stream()
                .map(CartLine::productId)
                .filter(id -> !products.containsKey(id))
                .map(UUID::toString)
                .collect(Collectors.joining(", "));
        if (!missing.isEmpty()) {
            throw new UnprocessableException(
                    "These products are no longer available, remove them from the cart: " + missing);
        }
    }

    private static OrderLine toOrderLine(CartLine line, ProductSnapshot product) {
        return new OrderLine(product.productId(), product.name(), product.price(), line.quantity());
    }
}
