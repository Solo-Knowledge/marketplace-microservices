package com.marketplace.order;

import com.marketplace.order.remote.ChargeOutcome;
import com.marketplace.order.remote.RemoteInventory;
import com.marketplace.order.remote.RemotePayment;
import com.marketplace.order.remote.ReserveOutcome;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Places one shop's order: reserve stock, charge, then keep or return the stock. There is no
 * transaction around the whole thing any more: each status change is its own short transaction, and
 * no transaction is open while a remote call is in flight. A failure between the steps leaves the
 * services out of step (scenarios M1-M4 in the phase 3 journal); phase 4 replaces this with a saga.
 */
@Component
class OrderPlacer {

    private final OrderRepository orders;
    private final RemoteInventory inventory;
    private final RemotePayment payments;
    private final TransactionTemplate transactions;

    OrderPlacer(OrderRepository orders, RemoteInventory inventory, RemotePayment payments,
            TransactionTemplate transactions) {
        this.orders = orders;
        this.inventory = inventory;
        this.payments = payments;
        this.transactions = transactions;
    }

    Order place(UUID checkoutId, String buyerId, UUID shopId, List<OrderLine> lines) {
        Order order = transactions.execute(status -> orders.save(new Order(checkoutId, buyerId, shopId, lines)));
        UUID orderId = order.getId();

        return switch (inventory.reserve(orderId, quantities(lines))) {
            case ReserveOutcome.Reserved reserved -> charge(update(orderId, Order::markReserved));
            case ReserveOutcome.Insufficient insufficient -> cancel(orderId, CancelReason.OUT_OF_STOCK);
            case ReserveOutcome.Contended contended -> cancel(orderId, CancelReason.CONTENTION);
            case ReserveOutcome.Unavailable unavailable -> {
                // The reservation may have gone through before the answer was lost.
                inventory.release(orderId);
                yield cancel(orderId, CancelReason.INVENTORY_UNAVAILABLE);
            }
        };
    }

    private Order charge(Order order) {
        UUID orderId = order.getId();
        return switch (payments.charge(orderId, order.getBuyerId(), order.getTotal())) {
            case ChargeOutcome.Succeeded succeeded -> {
                // If this fails the order is still paid; the stock stays reserved (scenario M2).
                inventory.commit(orderId);
                yield update(orderId, Order::markPaid);
            }
            case ChargeOutcome.Declined declined -> {
                inventory.release(orderId);
                yield cancel(orderId, CancelReason.PAYMENT_DECLINED);
            }
            case ChargeOutcome.Unavailable unavailable -> {
                // The charge may have gone through anyway (scenario M1).
                inventory.release(orderId);
                yield cancel(orderId, CancelReason.PAYMENT_UNAVAILABLE);
            }
        };
    }

    private Order cancel(UUID orderId, CancelReason reason) {
        return update(orderId, order -> order.cancel(reason));
    }

    private Order update(UUID orderId, Consumer<Order> change) {
        return transactions.execute(status -> {
            Order order = orders.findById(orderId).orElseThrow();
            change.accept(order);
            return order;
        });
    }

    private static Map<UUID, Integer> quantities(List<OrderLine> lines) {
        return lines.stream().collect(Collectors.toMap(
                OrderLine::getProductId, OrderLine::getQuantity, Integer::sum, TreeMap::new));
    }
}
