package com.marketplace.order;

import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.kafka.core.KafkaTemplate;

/** Puts payment-service's results straight on {@code payment-events}, the way payment-service writes them. */
record PaymentEvents(KafkaTemplate<String, String> kafka) {

    UUID succeeded(UUID orderId, UUID attemptId) {
        return send("PaymentSucceeded", orderId,
                "{\"attemptId\":\"" + attemptId + "\",\"orderId\":\"" + orderId + "\"}");
    }

    UUID failed(UUID orderId, UUID attemptId, String reason) {
        return send("PaymentFailed", orderId,
                "{\"attemptId\":\"" + attemptId + "\",\"orderId\":\"" + orderId + "\",\"reason\":\"" + reason + "\"}");
    }

    /** @return the message id */
    UUID send(String type, UUID orderId, String payload) {
        var messageId = UUID.randomUUID();
        send(messageId, type, orderId, payload);
        return messageId;
    }

    void send(UUID messageId, String type, UUID orderId, String payload) {
        var record = new ProducerRecord<>("payment-events", orderId.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        kafka.send(record).join();
    }
}
