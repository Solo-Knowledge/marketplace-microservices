package com.marketplace.order;

import com.marketplace.common.error.UnprocessableException;
import com.marketplace.order.OrderDtos.CheckoutOrder;
import com.marketplace.order.OrderDtos.CheckoutResponse;
import com.marketplace.order.remote.Monolith;
import com.marketplace.order.remote.MonolithDtos.CartLine;
import com.marketplace.order.remote.MonolithDtos.Product;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns a cart into one order per shop. The monolith is read outside the transaction; the orders, the
 * stock reservations to ask for and the OrderPlaced events are then written in one transaction, so
 * either all of them exist or none do.
 */
@Service
class CheckoutService {

    private final Monolith monolith;
    private final OrderRepository orders;
    private final SagaCommands commands;
    private final OrderEvents events;
    private final TransactionTemplate transaction;

    CheckoutService(Monolith monolith, OrderRepository orders, SagaCommands commands, OrderEvents events,
            PlatformTransactionManager transactionManager) {
        this.monolith = monolith;
        this.orders = orders;
        this.commands = commands;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    CheckoutResponse checkout(String buyerId) {
        List<CartLine> cartLines = monolith.cartOf(buyerId);
        if (cartLines.isEmpty()) {
            throw new UnprocessableException("Cart is empty");
        }
        Map<UUID, Product> products = monolith.products(cartLines.stream().map(CartLine::productId).toList());
        requireAllExist(cartLines, products);

        Map<UUID, List<CartLine>> linesByShop = cartLines.stream().collect(Collectors.groupingBy(
                line -> products.get(line.productId()).shopId(), LinkedHashMap::new, Collectors.toList()));

        UUID checkoutId = UUID.randomUUID();
        List<CheckoutOrder> placed = transaction.execute(status -> linesByShop.entrySet().stream()
                .map(shop -> place(checkoutId, buyerId, shop.getValue(), products))
                .toList());
        return new CheckoutResponse(checkoutId, placed);
    }

    private CheckoutOrder place(UUID checkoutId, String buyerId, List<CartLine> shopLines,
            Map<UUID, Product> products) {
        Product first = products.get(shopLines.getFirst().productId());
        List<OrderLine> lines = shopLines.stream()
                .map(line -> toOrderLine(line, products.get(line.productId())))
                .toList();
        Order order = orders.save(new Order(checkoutId, buyerId, first.shopId(), first.shopName(),
                first.ownerId(), lines));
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
