package com.marketplace.order;

import com.marketplace.inventory.InventoryApi;
import com.marketplace.inventory.ReservationLine;
import com.marketplace.inventory.ReservationResult;
import com.marketplace.payment.PaymentApi;
import com.marketplace.payment.PaymentResult;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Places one shop's order in one transaction: reserve stock, charge, then keep or return the stock. */
@Component
class OrderPlacer {

    private final OrderRepository orders;
    private final InventoryApi inventory;
    private final PaymentApi payments;
    private final TransactionTemplate transactions;

    OrderPlacer(OrderRepository orders, InventoryApi inventory, PaymentApi payments,
            TransactionTemplate transactions) {
        this.orders = orders;
        this.inventory = inventory;
        this.payments = payments;
        this.transactions = transactions;
    }

    Order place(UUID checkoutId, String buyerId, UUID shopId, List<OrderLine> lines) {
        return transactions.execute(status -> {
            Order order = orders.save(new Order(checkoutId, buyerId, shopId, lines));
            var reservation = inventory.reserve(order.getId(), lines.stream()
                    .map(line -> new ReservationLine(line.getProductId(), line.getQuantity()))
                    .toList());
            switch (reservation) {
                case ReservationResult.Insufficient insufficient -> order.cancel(CancelReason.OUT_OF_STOCK);
                case ReservationResult.Reserved reserved -> charge(order);
            }
            return order;
        });
    }

    /** Records an order that could not be placed because other buyers kept winning the race. */
    Order recordContention(UUID checkoutId, String buyerId, UUID shopId, List<OrderLine> lines) {
        return transactions.execute(status -> {
            Order order = new Order(checkoutId, buyerId, shopId, lines);
            order.cancel(CancelReason.CONTENTION);
            return orders.save(order);
        });
    }

    private void charge(Order order) {
        order.markReserved();
        switch (payments.charge(order.getId(), order.getBuyerId(), order.getTotal())) {
            case PaymentResult.Succeeded succeeded -> {
                inventory.commit(order.getId());
                order.markPaid();
            }
            case PaymentResult.Declined declined -> {
                inventory.release(order.getId());
                order.cancel(CancelReason.PAYMENT_DECLINED);
            }
        }
    }
}
