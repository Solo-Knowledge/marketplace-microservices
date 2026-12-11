package com.marketplace.order;

import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.kafka.core.KafkaTemplate;

/** Puts shipping-service's events straight on {@code shipping-events}, the way shipping-service writes them. */
record ShipmentEvents(KafkaTemplate<String, String> kafka) {

    UUID dispatched(UUID orderId, String code) {
        return send("ShipmentDispatched", orderId, payload(orderId, code));
    }

    UUID delivered(UUID orderId, String code) {
        return send("ShipmentDelivered", orderId, payload(orderId, code));
    }

    /** @return the message id */
    UUID send(String type, UUID orderId, String payload) {
        var messageId = UUID.randomUUID();
        send(messageId, type, orderId, payload);
        return messageId;
    }

    void send(UUID messageId, String type, UUID orderId, String payload) {
        var record = new ProducerRecord<>("shipping-events", orderId.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        kafka.send(record).join();
    }

    static String payload(UUID orderId, String code) {
        return "{\"orderId\":\"" + orderId + "\",\"trackingCode\":\"" + code + "\"}";
    }
}
