package com.marketplace.order;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Topics;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Takes shipping-service's events. Each runs once per message id, in one transaction. */
@Component
class ShipmentListener {

    private static final Logger log = LoggerFactory.getLogger(ShipmentListener.class);

    record ShipmentDispatched(UUID orderId, String trackingCode) {
    }

    record ShipmentDelivered(UUID orderId, String trackingCode) {
    }

    private final IdempotentConsumer idempotentConsumer;
    private final OrderService orders;

    ShipmentListener(IdempotentConsumer idempotentConsumer, OrderService orders) {
        this.idempotentConsumer = idempotentConsumer;
        this.orders = orders;
    }

    @KafkaListener(topics = Topics.SHIPPING_EVENTS, groupId = "order-service")
    void onEvent(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        switch (message.type()) {
            case "ShipmentDispatched" -> {
                ShipmentDispatched event = idempotentConsumer.read(message, ShipmentDispatched.class);
                require(event.orderId());
                if (event.trackingCode() == null || event.trackingCode().isBlank()) {
                    throw new InvalidMessageException("ShipmentDispatched has no trackingCode");
                }
                idempotentConsumer.process(message,
                        m -> orders.shipmentDispatched(event.orderId(), event.trackingCode()));
            }
            case "ShipmentDelivered" -> {
                ShipmentDelivered event = idempotentConsumer.read(message, ShipmentDelivered.class);
                require(event.orderId());
                idempotentConsumer.process(message,
                        m -> orders.shipmentDelivered(event.orderId(), event.trackingCode()));
            }
            default -> log.debug("Ignoring {} {}", message.type(), message.id());
        }
    }

    private static void require(UUID orderId) {
        if (orderId == null) {
            throw new InvalidMessageException("Shipment event has no orderId");
        }
    }
}
