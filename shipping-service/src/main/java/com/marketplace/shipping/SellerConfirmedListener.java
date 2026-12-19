package com.marketplace.shipping;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Topics;
import com.marketplace.common.tracing.TraceContexts;
import java.time.Duration;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Schedules a shipment for every order the seller confirmed. Only the order id is read from the snapshot. */
@Component
class SellerConfirmedListener {

    private static final Logger log = LoggerFactory.getLogger(SellerConfirmedListener.class);

    record OrderSellerConfirmed(UUID orderId) {
    }

    private final IdempotentConsumer idempotentConsumer;
    private final ShipmentRepository shipments;
    private final TraceContexts traces;
    private final double dispatchDelaySeconds;

    SellerConfirmedListener(IdempotentConsumer idempotentConsumer, ShipmentRepository shipments,
                            TraceContexts traces,
                            @Value("${marketplace.shipping.dispatch-delay}") Duration dispatchDelay) {
        this.idempotentConsumer = idempotentConsumer;
        this.shipments = shipments;
        this.traces = traces;
        this.dispatchDelaySeconds = dispatchDelay.toMillis() / 1000.0;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS, groupId = "shipping-service")
    void onEvent(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        if (!"OrderSellerConfirmed".equals(message.type())) {
            log.debug("Ignoring {} {}", message.type(), message.id());
            return;
        }
        OrderSellerConfirmed event = idempotentConsumer.read(message, OrderSellerConfirmed.class);
        if (event.orderId() == null) {
            throw new InvalidMessageException("OrderSellerConfirmed " + message.id() + " has no orderId");
        }
        idempotentConsumer.process(message, m -> {
            // The same order may arrive under another message id; it is still one shipment.
            shipments.createIfAbsent(event.orderId(), dispatchDelaySeconds, traces.current());
        });
    }
}
