package com.marketplace.cart;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.Topics;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Empties the ordered products out of the buyer's cart once an order has been placed. */
@Component
class OrderPlacedListener {

    private static final String ORDER_PLACED = "OrderPlaced";

    // Only what this module needs; the rest of the event is ignored (ADR-002).
    record OrderPlaced(String buyerId, List<Line> lines) {
        record Line(UUID productId) {
        }
    }

    private final IdempotentConsumer consumer;
    private final CartApi cart;

    OrderPlacedListener(IdempotentConsumer consumer, CartApi cart) {
        this.consumer = consumer;
        this.cart = cart;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "monolith")
    void onOrderEvent(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        if (!ORDER_PLACED.equals(message.type())) {
            return;
        }
        consumer.process(message, m -> {
            OrderPlaced placed = consumer.read(m, OrderPlaced.class);
            cart.removeProducts(placed.buyerId(),
                    placed.lines().stream().map(OrderPlaced.Line::productId).toList());
        });
    }
}
