package com.marketplace.order;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Topics;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Takes payment's results for {@code ChargePayment}. Each runs once per message id, in one transaction. */
@Component
class PaymentResultListener {

    private static final Logger log = LoggerFactory.getLogger(PaymentResultListener.class);

    record PaymentSucceeded(UUID attemptId, UUID orderId) {
    }

    record PaymentFailed(UUID attemptId, UUID orderId, String reason) {
    }

    private final IdempotentConsumer idempotentConsumer;
    private final OrderService orders;

    PaymentResultListener(IdempotentConsumer idempotentConsumer, OrderService orders) {
        this.idempotentConsumer = idempotentConsumer;
        this.orders = orders;
    }

    @KafkaListener(topics = Topics.PAYMENT_EVENTS, groupId = "order-service")
    void onResult(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        switch (message.type()) {
            case "PaymentSucceeded" -> {
                PaymentSucceeded result = idempotentConsumer.read(message, PaymentSucceeded.class);
                require(result.orderId(), result.attemptId());
                idempotentConsumer.process(message, m -> orders.paymentSucceeded(result.orderId(), result.attemptId()));
            }
            case "PaymentFailed" -> {
                PaymentFailed result = idempotentConsumer.read(message, PaymentFailed.class);
                require(result.orderId(), result.attemptId());
                idempotentConsumer.process(message,
                        m -> orders.paymentFailed(result.orderId(), result.attemptId(), result.reason(),
                                Instant.now()));
            }
            default -> log.debug("Ignoring {} {}", message.type(), message.id());
        }
    }

    private static void require(UUID orderId, UUID attemptId) {
        if (orderId == null || attemptId == null) {
            throw new InvalidMessageException("Result has no orderId or attemptId");
        }
    }
}
