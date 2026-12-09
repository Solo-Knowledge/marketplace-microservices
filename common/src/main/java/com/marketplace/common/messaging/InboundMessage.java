package com.marketplace.common.messaging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;

/** A consumed record reduced to what handlers need: the message id, type, key and raw JSON payload. */
public record InboundMessage(UUID id, String type, String key, String payload) {

    /** @throws InvalidMessageException if {@code message-id} or {@code message-type} is missing or the id is not a UUID */
    public static InboundMessage from(ConsumerRecord<String, String> record) {
        String rawId = header(record, MessageHeaderNames.MESSAGE_ID);
        String type = header(record, MessageHeaderNames.MESSAGE_TYPE);
        UUID id;
        try {
            id = UUID.fromString(rawId);
        } catch (IllegalArgumentException e) {
            throw new InvalidMessageException("Header " + MessageHeaderNames.MESSAGE_ID + " is not a UUID: " + rawId, e);
        }
        return new InboundMessage(id, type, record.key(), record.value());
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            throw new InvalidMessageException("Missing header " + name + " on " + record.topic() + "-"
                    + record.partition() + "@" + record.offset());
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
