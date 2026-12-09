package com.marketplace.order;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Takes inventory's answers to {@code ReserveStock}. Each runs once per message id, in one transaction. */
@Component
class InventoryReplyListener {

    private static final Logger log = LoggerFactory.getLogger(InventoryReplyListener.class);

    record StockReserved(UUID orderId) {
    }

    record StockReservationFailed(UUID orderId) {
    }

    private final IdempotentConsumer idempotentConsumer;
    private final OrderService orders;
    private final Duration paymentDeadline;

    InventoryReplyListener(IdempotentConsumer idempotentConsumer, OrderService orders,
            @Value("${marketplace.order.payment-deadline:15m}") Duration paymentDeadline) {
        this.idempotentConsumer = idempotentConsumer;
        this.orders = orders;
        this.paymentDeadline = paymentDeadline;
    }

    @KafkaListener(topics = Topics.INVENTORY_EVENTS, groupId = "order-service")
    void onReply(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        switch (message.type()) {
            case "StockReserved" -> {
                StockReserved reply = idempotentConsumer.read(message, StockReserved.class);
                requireOrderId(reply.orderId());
                idempotentConsumer.process(message,
                        m -> orders.stockReserved(reply.orderId(), Instant.now().plus(paymentDeadline)));
            }
            case "StockReservationFailed" -> {
                StockReservationFailed reply = idempotentConsumer.read(message, StockReservationFailed.class);
                requireOrderId(reply.orderId());
                idempotentConsumer.process(message, m -> orders.stockReservationFailed(reply.orderId()));
            }
            default -> log.debug("Ignoring {} {}", message.type(), message.id());
        }
    }

    private static void requireOrderId(UUID orderId) {
        if (orderId == null) {
            throw new InvalidMessageException("Reply has no orderId");
        }
    }
}
