package com.marketplace.order;

import com.marketplace.common.error.UnprocessableException;
import com.marketplace.common.tracing.TraceContexts;
import com.marketplace.order.OrderDtos.CheckoutOrder;
import com.marketplace.order.OrderDtos.CheckoutResponse;
import com.marketplace.order.remote.Catalog;
import com.marketplace.order.remote.CartDtos.CartLine;
import com.marketplace.order.remote.CartDtos.CartView;
import com.marketplace.order.remote.Carts;
import com.marketplace.order.remote.CatalogDtos.Product;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns a cart into one order per shop. The cart and the products are read outside the transaction; the orders, the
 * stock reservations to ask for and the OrderPlaced events are then written in one transaction, so
 * either all of them exist or none do.
 */
@Service
class CheckoutService {

    private final Carts carts;
    private final Catalog catalog;
    private final Checkouts checkouts;
    private final OrderRepository orders;
    private final SagaCommands commands;
    private final OrderEvents events;
    private final TraceContexts traces;
    private final TransactionTemplate transaction;

    CheckoutService(Carts carts, Catalog catalog, Checkouts checkouts, OrderRepository orders, SagaCommands commands, OrderEvents events,
            TraceContexts traces, PlatformTransactionManager transactionManager) {
        this.carts = carts;
        this.catalog = catalog;
        this.checkouts = checkouts;
        this.orders = orders;
        this.commands = commands;
        this.events = events;
        this.traces = traces;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    record CheckoutResult(CheckoutResponse response, boolean replayed) {
    }

    CheckoutResult checkout(String buyerId, @Nullable String idempotencyKey) {
        if (idempotencyKey != null) {
            Optional<UUID> known = checkouts.byKey(buyerId, idempotencyKey);
            if (known.isPresent()) {
                return replay(known.get());
            }
        }
        CartView cart = carts.cartOf(buyerId);
        Optional<UUID> sameCart = checkouts.byCartVersion(buyerId, cart.version());
        if (sameCart.isPresent()) {
            return replay(sameCart.get());
        }
        if (cart.lines().isEmpty()) {
            throw new UnprocessableException("Cart is empty");
        }
        List<CartLine> cartLines = cart.lines();
        Map<UUID, Product> products = catalog.products(cartLines.stream().map(CartLine::productId).toList());
        requireAllExist(cartLines, products);

        Map<UUID, List<CartLine>> linesByShop = cartLines.stream().collect(Collectors.groupingBy(
                line -> products.get(line.productId()).shopId(), LinkedHashMap::new, Collectors.toList()));

        UUID checkoutId = UUID.randomUUID();
        try {
            List<CheckoutOrder> placed = transaction.execute(status -> {
                List<CheckoutOrder> created = linesByShop.entrySet().stream()
                        .map(shop -> place(checkoutId, buyerId, cart.version(), shop.getValue(), products))
                        .toList();
                checkouts.record(checkoutId, buyerId, cart.version(), idempotencyKey);
                return created;
            });
            return new CheckoutResult(new CheckoutResponse(checkoutId, placed), false);
        } catch (DuplicateKeyException ex) {
            // A concurrent checkout of the same cart (or with the same key) won; return its orders.
            Optional<UUID> winner = idempotencyKey == null ? Optional.empty()
                    : checkouts.byKey(buyerId, idempotencyKey);
            if (winner.isEmpty()) {
                winner = checkouts.byCartVersion(buyerId, cart.version());
            }
            if (winner.isEmpty()) {
                throw ex;
            }
            return replay(winner.get());
        }
    }

    private CheckoutResult replay(UUID checkoutId) {
        List<CheckoutOrder> existing = orders.findByCheckoutIdOrderByCreatedAtAscIdAsc(checkoutId).stream()
                .map(CheckoutOrder::from)
                .toList();
        return new CheckoutResult(new CheckoutResponse(checkoutId, existing), true);
    }

    private CheckoutOrder place(UUID checkoutId, String buyerId, long cartVersion, List<CartLine> shopLines,
            Map<UUID, Product> products) {
        Product first = products.get(shopLines.getFirst().productId());
        List<OrderLine> lines = shopLines.stream()
                .map(line -> toOrderLine(line, products.get(line.productId())))
                .toList();
        Order order = orders.save(new Order(checkoutId, buyerId, first.shopId(), first.shopName(),
                first.ownerId(), lines, cartVersion).tracedBy(traces.current()));
        commands.reserveStock(order);
        events.publish(order, "OrderPlaced");
        return CheckoutOrder.from(order);
    }

    private static void requireAllExist(List<CartLine> lines, Map<UUID, Product> products) {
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

    private static OrderLine toOrderLine(CartLine line, Product product) {
        return new OrderLine(product.productId(), product.name(), product.price(), line.quantity());
    }
}
