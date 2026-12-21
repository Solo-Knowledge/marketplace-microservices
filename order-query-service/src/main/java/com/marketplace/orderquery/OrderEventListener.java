package com.marketplace.orderquery;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.Topics;
import java.util.Set;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Feeds every order event into the read model. */
@Component
class OrderEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    private static final Set<String> TYPES = Set.of("OrderPlaced", "OrderReserved", "OrderPaymentStarted",
            "OrderPaid", "OrderPaymentFailed", "OrderSellerConfirmed", "OrderShipped", "OrderDelivered",
            "OrderCancelled");

    private final IdempotentConsumer idempotentConsumer;
    private final OrderProjection projection;

    OrderEventListener(IdempotentConsumer idempotentConsumer, OrderProjection projection) {
        this.idempotentConsumer = idempotentConsumer;
        this.projection = projection;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "order-query-service")
    void onEvent(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        if (!TYPES.contains(message.type())) {
            log.warn("Ignoring unknown order event type {} {}", message.type(), message.id());
            return;
        }
        OrderEvent event = idempotentConsumer.read(message, OrderEvent.class);
        event.requireComplete(message.type(), message.id());
        idempotentConsumer.process(message, m -> projection.apply(message.type(), event));
    }
}
