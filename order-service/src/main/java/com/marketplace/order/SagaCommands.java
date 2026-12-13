package com.marketplace.order;

import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** The commands the order saga sends to the other services. Call inside the transaction that decided to. */
@Component
class SagaCommands {

    /** {@code flashSaleId} is null for a cart order; a flash sale order has one line of quantity 1. */
    record ReserveStock(UUID orderId, List<StockLine> lines, @Nullable UUID flashSaleId, String buyerId) {
    }

    record StockLine(UUID productId, int quantity) {
    }

    record CommitStock(UUID orderId) {
    }

    record ReleaseStock(UUID orderId) {
    }

    record ChargePayment(UUID attemptId, UUID orderId, String buyerId, BigDecimal amount) {
    }

    private final Outbox outbox;

    SagaCommands(Outbox outbox) {
        this.outbox = outbox;
    }

    void reserveStock(Order order) {
        List<StockLine> lines = order.getLines().stream()
                .map(line -> new StockLine(line.getProductId(), line.getQuantity()))
                .toList();
        outbox.append(Topics.INVENTORY_COMMANDS, key(order.getId()), "ReserveStock",
                new ReserveStock(order.getId(), lines, order.getFlashSaleId(), order.getBuyerId()));
    }

    void commitStock(UUID orderId) {
        outbox.append(Topics.INVENTORY_COMMANDS, key(orderId), "CommitStock", new CommitStock(orderId));
    }

    void releaseStock(UUID orderId) {
        outbox.append(Topics.INVENTORY_COMMANDS, key(orderId), "ReleaseStock", new ReleaseStock(orderId));
    }

    void chargePayment(Order order) {
        outbox.append(Topics.PAYMENT_COMMANDS, key(order.getId()), "ChargePayment",
                new ChargePayment(order.getPaymentAttemptId(), order.getId(), order.getBuyerId(), order.getTotal()));
    }

    private static String key(UUID orderId) {
        return orderId.toString();
    }
}
