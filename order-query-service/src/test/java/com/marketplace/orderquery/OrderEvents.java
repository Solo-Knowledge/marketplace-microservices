package com.marketplace.orderquery;

import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Sends order events to {@code order-events}, keyed by order id like the real publisher. */
record OrderEvents(KafkaTemplate<String, String> kafka) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    UUID send(String type, String payload) {
        UUID messageId = UUID.randomUUID();
        send(messageId, type, payload);
        return messageId;
    }

    void send(UUID messageId, String type, String payload) {
        String key = JSON.readTree(payload).get("orderId").asString();
        var record = new ProducerRecord<>("order-events", key, payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        kafka.send(record).join();
    }

    /** Stable per order, so every event of one order carries the same shop, checkout and product. */
    private static String derived(UUID orderId, String what) {
        return UUID.nameUUIDFromBytes((orderId + what).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** A full OrderSnapshot; an override whose value is {@code null} removes that field. */
    static String payload(UUID orderId, String status, long version, Map<String, Object> overrides) {
        Instant createdAt = Instant.parse("2026-12-01T03:00:00Z");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderId", orderId.toString());
        body.put("checkoutId", derived(orderId, "checkout"));
        body.put("buyerId", "b1");
        body.put("shopId", derived(orderId, "shop"));
        body.put("shopName", "Shop");
        body.put("sellerId", "s1");
        body.put("status", status);
        body.put("cancelReason", null);
        body.put("total", "20.00");
        body.put("paymentDeadline", null);
        body.put("paymentAttemptId", null);
        body.put("paymentFailure", null);
        body.put("trackingCode", null);
        body.put("cartVersion", 3);
        body.put("flashSaleId", null);
        body.put("lines", List.of(Map.of("productId", derived(orderId, "product"), "productName", "Áo dài",
                "unitPrice", "10.00", "quantity", 2)));
        body.put("createdAt", createdAt.toString());
        body.put("updatedAt", createdAt.plusSeconds(60 * version).toString());
        body.put("version", version);
        overrides.forEach((name, value) -> {
            if (value == null) {
                body.remove(name);
            } else {
                body.put(name, value);
            }
        });
        return JSON.writeValueAsString(body);
    }
}
