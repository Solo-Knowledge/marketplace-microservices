package com.marketplace.cart;

import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Topics;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Removes the ordered lines from the buyer's cart once an order has been placed, except the lines the buyer
 * changed after checkout. There is no processed-messages log: the conditional removal is idempotent by itself.
 */
@Component
class OrderPlacedListener {

    private static final String ORDER_PLACED = "OrderPlaced";

    // Only what this service needs; the rest of the event is ignored (ADR-002).
    record OrderPlaced(String buyerId, UUID flashSaleId, Long cartVersion, List<Line> lines) {
        record Line(UUID productId) {
        }
    }

    private final CartStore store;
    private final JsonMapper jsonMapper;

    OrderPlacedListener(CartStore store, JsonMapper jsonMapper) {
        this.store = store;
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "cart-service")
    void onOrderEvent(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        if (!ORDER_PLACED.equals(message.type())) {
            return;
        }
        OrderPlaced placed = read(message);
        if (placed.flashSaleId() != null) {
            // "Buy now" never went through the cart: there is nothing to remove, and no cartVersion to check.
            return;
        }
        if (placed.buyerId() == null || placed.cartVersion() == null || placed.lines() == null
                || placed.lines().stream().anyMatch(line -> line == null || line.productId() == null)) {
            throw new InvalidMessageException("OrderPlaced " + message.id() + " has no buyerId, cartVersion or lines");
        }
        store.removeOrdered(placed.buyerId(), placed.cartVersion(),
                placed.lines().stream().map(OrderPlaced.Line::productId).toList());
    }

    private OrderPlaced read(InboundMessage message) {
        try {
            OrderPlaced placed = jsonMapper.readValue(message.payload(), OrderPlaced.class);
            if (placed == null) {
                throw new InvalidMessageException("OrderPlaced " + message.id() + " is empty");
            }
            return placed;
        } catch (JacksonException e) {
            throw new InvalidMessageException("Cannot read OrderPlaced " + message.id() + ": " + e.getOriginalMessage(), e);
        }
    }
}
