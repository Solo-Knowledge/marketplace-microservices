package com.marketplace.order;

import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import com.marketplace.common.tracing.TraceContexts;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The commands the order saga sends to the other services. Call inside the transaction that decided to. Each one
 * continues the trace of the order's checkout.
 */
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
    private final TraceContexts traces;

    SagaCommands(Outbox outbox, TraceContexts traces) {
        this.outbox = outbox;
        this.traces = traces;
    }

    void reserveStock(Order order) {
        List<StockLine> lines = order.getLines().stream()
                .map(line -> new StockLine(line.getProductId(), line.getQuantity()))
                .toList();
        send(Topics.INVENTORY_COMMANDS, order, "ReserveStock",
                new ReserveStock(order.getId(), lines, order.getFlashSaleId(), order.getBuyerId()));
    }

    void commitStock(Order order) {
        send(Topics.INVENTORY_COMMANDS, order, "CommitStock", new CommitStock(order.getId()));
    }

    void releaseStock(Order order) {
        send(Topics.INVENTORY_COMMANDS, order, "ReleaseStock", new ReleaseStock(order.getId()));
    }

    void chargePayment(Order order) {
        send(Topics.PAYMENT_COMMANDS, order, "ChargePayment",
                new ChargePayment(order.getPaymentAttemptId(), order.getId(), order.getBuyerId(), order.getTotal()));
    }

    private void send(String topic, Order order, String type, Object command) {
        outbox.append(topic, order.getId().toString(), type, command, traces.continuing(order.getTraceContext()));
    }
}
