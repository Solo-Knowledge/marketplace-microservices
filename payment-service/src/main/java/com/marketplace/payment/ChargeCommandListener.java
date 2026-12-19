package com.marketplace.payment;

import com.marketplace.common.messaging.IdempotentConsumer;
import com.marketplace.common.messaging.InboundMessage;
import com.marketplace.common.messaging.InvalidMessageException;
import com.marketplace.common.messaging.Topics;
import com.marketplace.common.tracing.TraceContexts;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Records the order saga's payment commands as attempts. It never calls the wallet: {@link AttemptRunner} does. */
@Component
class ChargeCommandListener {

    private static final Logger log = LoggerFactory.getLogger(ChargeCommandListener.class);

    record ChargePayment(UUID attemptId, UUID orderId, String buyerId, BigDecimal amount) {
    }

    private final IdempotentConsumer idempotentConsumer;
    private final PaymentAttemptRepository attempts;
    private final TraceContexts traces;

    ChargeCommandListener(IdempotentConsumer idempotentConsumer, PaymentAttemptRepository attempts,
                          TraceContexts traces) {
        this.idempotentConsumer = idempotentConsumer;
        this.attempts = attempts;
        this.traces = traces;
    }

    @KafkaListener(topics = Topics.PAYMENT_COMMANDS, groupId = "payment-service")
    void onCommand(ConsumerRecord<String, String> record) {
        InboundMessage message = InboundMessage.from(record);
        if (!"ChargePayment".equals(message.type())) {
            log.debug("Ignoring {} {}", message.type(), message.id());
            return;
        }
        ChargePayment command = idempotentConsumer.read(message, ChargePayment.class);
        if (command.attemptId() == null || command.orderId() == null || command.buyerId() == null
                || command.buyerId().isBlank() || command.amount() == null
                || command.amount().signum() <= 0) {
            throw new InvalidMessageException("ChargePayment " + message.id() + " is missing a field or has no "
                    + "positive amount");
        }
        idempotentConsumer.process(message, m -> {
            // The same attempt may arrive under another message id; it is still one attempt.
            if (!attempts.existsById(command.attemptId())) {
                attempts.save(new PaymentAttempt(command.attemptId(), command.orderId(), command.buyerId(),
                        command.amount(), Instant.now(), traces.current()));
            }
        });
    }
}
