package com.marketplace.orderquery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "marketplace.kafka.retry-interval=100ms")
@Import(TestcontainersConfiguration.class)
class OrderProjectionTests {

    private static final Instant CREATED = Instant.parse("2026-12-01T03:00:00Z");

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    OrderProjection projection;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JsonMapper json;

    final UUID orderId = UUID.randomUUID();

    OrderEvents events() {
        return new OrderEvents(kafkaTemplate);
    }

    @Test
    void orderPlaced_createsOrderLinesAndTimeline() {
        String payload = OrderEvents.payload(orderId, "PENDING", 0, Map.of());
        UUID messageId = events().send("OrderPlaced", payload);
        awaitProcessed(messageId);

        var row = row(orderId);
        var node = json.readTree(payload);
        assertThat(row.get("order_id")).isEqualTo(orderId);
        assertThat(row.get("checkout_id")).isEqualTo(UUID.fromString(node.get("checkoutId").asString()));
        assertThat(row.get("buyer_id")).isEqualTo("b1");
        assertThat(row.get("shop_id")).isEqualTo(UUID.fromString(node.get("shopId").asString()));
        assertThat(row.get("shop_name")).isEqualTo("Shop");
        assertThat(row.get("seller_id")).isEqualTo("s1");
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("cancel_reason")).isNull();
        assertThat((BigDecimal) row.get("total")).isEqualByComparingTo("20.00");
        assertThat(row.get("flash_sale_id")).isNull();
        assertThat(row.get("payment_deadline")).isNull();
        assertThat(row.get("tracking_code")).isNull();
        assertThat(instant(row.get("created_at"))).isEqualTo(CREATED);
        assertThat(instant(row.get("updated_at"))).isEqualTo(CREATED);
        assertThat(row.get("version")).isEqualTo(0L);
        assertThat(row.get("paid_at")).isNull();
        assertThat(row.get("search_text")).isEqualTo("ao dai");

        var lines = lineRows(orderId);
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).get("position")).isEqualTo(0);
        assertThat(lines.get(0).get("product_name")).isEqualTo("Áo dài");
        assertThat((BigDecimal) lines.get(0).get("unit_price")).isEqualByComparingTo("10.00");
        assertThat(lines.get(0).get("quantity")).isEqualTo(2);

        var timeline = timeline(orderId);
        assertThat(timeline).hasSize(1);
        assertThat(timeline.get(0)).containsEntry("version", 0L).containsEntry("event_type", "OrderPlaced")
                .containsEntry("status", "PENDING");
    }

    @Test
    void sameMessageTwice_changesNothing() {
        UUID messageId = UUID.randomUUID();
        String payload = OrderEvents.payload(orderId, "PENDING", 0, Map.of());
        events().send(messageId, "OrderPlaced", payload);
        events().send(messageId, "OrderPlaced", payload);
        awaitMarker();

        assertThat(count("orders", orderId)).isEqualTo(1);
        assertThat(count("order_lines", orderId)).isEqualTo(1);
        assertThat(count("order_timeline", orderId)).isEqualTo(1);
    }

    @Test
    void sameEventUnderANewMessageId_changesNothing() {
        String payload = OrderEvents.payload(orderId, "PENDING", 0, Map.of());
        events().send("OrderPlaced", payload);
        events().send("OrderPlaced", payload);
        awaitMarker();

        assertThat(count("orders", orderId)).isEqualTo(1);
        assertThat(count("order_lines", orderId)).isEqualTo(1);
        assertThat(count("order_timeline", orderId)).isEqualTo(1);
    }

    @Test
    void eventsOutOfOrder_endInTheNewestState_withAFullTimeline() {
        events().send("OrderPaid", OrderEvents.payload(orderId, "PAID", 3, Map.of()));
        events().send("OrderPlaced", OrderEvents.payload(orderId, "PENDING", 0, Map.of()));
        events().send("OrderPaymentStarted", OrderEvents.payload(orderId, "PAYING", 2, Map.of()));
        events().send("OrderReserved", OrderEvents.payload(orderId, "RESERVED", 1, Map.of()));
        awaitMarker();

        assertThat(row(orderId)).containsEntry("status", "PAID").containsEntry("version", 3L);
        assertThat(timeline(orderId).stream().map(r -> r.get("version")).toList()).containsExactly(0L, 1L, 2L, 3L);
    }

    @Test
    void orderPaidAfterSellerConfirmed_stillSetsPaidAt() {
        events().send("OrderSellerConfirmed", OrderEvents.payload(orderId, "SELLER_CONFIRMED", 4, Map.of()));
        events().send("OrderPaid", OrderEvents.payload(orderId, "PAID", 3, Map.of()));
        awaitMarker();

        assertThat(row(orderId)).containsEntry("status", "SELLER_CONFIRMED");
        assertThat(instant(row(orderId).get("paid_at"))).isEqualTo(CREATED.plusSeconds(3 * 60));
    }

    @Test
    void laterEvents_keepPaidAt() {
        events().send("OrderPaid", OrderEvents.payload(orderId, "PAID", 3, Map.of()));
        events().send("OrderSellerConfirmed", OrderEvents.payload(orderId, "SELLER_CONFIRMED", 4, Map.of()));
        events().send("OrderShipped", OrderEvents.payload(orderId, "SHIPPING", 5,
                Map.of("trackingCode", "MP0123456789")));
        awaitMarker();

        assertThat(row(orderId)).containsEntry("status", "SHIPPING").containsEntry("tracking_code", "MP0123456789");
        assertThat(instant(row(orderId).get("paid_at"))).isEqualTo(CREATED.plusSeconds(3 * 60));
    }

    @Test
    void oldEventWithoutNewerFields_isApplied() {
        Map<String, Object> overrides = new HashMap<>();
        overrides.put("cartVersion", null);
        overrides.put("flashSaleId", null);
        overrides.put("trackingCode", null);
        UUID messageId = events().send("OrderPlaced", OrderEvents.payload(orderId, "PENDING", 0, overrides));
        awaitProcessed(messageId);

        assertThat(row(orderId)).containsEntry("flash_sale_id", null);
    }

    @Test
    void unknownStatus_isKept() {
        UUID messageId = events().send("OrderDelivered", OrderEvents.payload(orderId, "RETURNED", 6, Map.of()));
        awaitProcessed(messageId);

        assertThat(row(orderId)).containsEntry("status", "RETURNED");
    }

    @Test
    void unknownEventType_isIgnored() {
        events().send("OrderArchived", OrderEvents.payload(orderId, "PENDING", 0, Map.of()));
        awaitMarker();

        assertThat(count("orders", orderId)).isZero();
    }

    @Test
    void eventWithoutRequiredField_goesToDlt_andLaterEventsAreApplied() {
        Map<String, Object> overrides = new HashMap<>();
        overrides.put("buyerId", null);
        events().send("OrderPlaced", OrderEvents.payload(orderId, "PENDING", 0, overrides));
        UUID later = events().send("OrderReserved", OrderEvents.payload(orderId, "RESERVED", 1, Map.of()));
        awaitProcessed(later);

        assertThat(readTopic("order-events-dlt", orderId.toString())).hasSize(1);
        assertThat(row(orderId)).containsEntry("version", 1L);
    }

    @Test
    void replayAfterTruncate_rebuildsTheSameRows() {
        String[][] steps = {{"OrderPlaced", "PENDING"}, {"OrderReserved", "RESERVED"},
                {"OrderPaymentStarted", "PAYING"}, {"OrderPaid", "PAID"}};
        List<UUID> ids = new ArrayList<>();
        for (int version = 0; version < steps.length; version++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            events().send(id, steps[version][0], OrderEvents.payload(orderId, steps[version][1], version, Map.of()));
        }
        awaitAllProcessed(ids);
        var before = List.of(orderRows(), lineRows(orderId), timeline(orderId));

        jdbc.execute("TRUNCATE orders, order_lines, order_timeline, processed_messages CASCADE");
        for (int version = 0; version < steps.length; version++) {
            events().send(ids.get(version), steps[version][0],
                    OrderEvents.payload(orderId, steps[version][1], version, Map.of()));
        }
        awaitAllProcessed(ids);

        assertThat(List.of(orderRows(), lineRows(orderId), timeline(orderId))).isEqualTo(before);
    }

    @Test
    void searchText_isTheSameForComposedAndDecomposedNames() {
        String composed = Normalizer.normalize("Điện thoại CỔ", Normalizer.Form.NFC);
        String decomposed = Normalizer.normalize(composed, Normalizer.Form.NFD);

        assertThat(searchTextOf(composed)).isEqualTo("dien thoai co");
        assertThat(searchTextOf(decomposed)).isEqualTo("dien thoai co");
    }

    // --- helpers

    private String searchTextOf(String productName) {
        UUID id = UUID.randomUUID();
        var node = json.readTree(OrderEvents.payload(id, "PENDING", 0, Map.of("lines", List.of(Map.of(
                "productId", UUID.randomUUID().toString(), "productName", productName,
                "unitPrice", "10.00", "quantity", 1)))));
        OrderEvent event = json.treeToValue(node, OrderEvent.class);
        tx.executeWithoutResult(status -> projection.apply("OrderPlaced", event));
        return (String) row(id).get("search_text");
    }

    /** A marker order sent after the test's events: once it is applied, the earlier ones have been seen. */
    private void awaitMarker() {
        UUID marker = UUID.randomUUID();
        UUID messageId = events().send("OrderPlaced", OrderEvents.payload(marker, "PENDING", 0, Map.of()));
        // Different keys may sit in different partitions, so give the test's own order time to be seen first.
        awaitProcessed(messageId);
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void awaitProcessed(UUID messageId) {
        await().atMost(30, TimeUnit.SECONDS).until(() -> jdbc.queryForObject(
                "SELECT count(*) FROM processed_messages WHERE message_id = ?", Integer.class, messageId) == 1);
    }

    private void awaitAllProcessed(List<UUID> ids) {
        ids.forEach(this::awaitProcessed);
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.queryForMap("SELECT * FROM orders WHERE order_id = ?", id);
    }

    private List<Map<String, Object>> orderRows() {
        return jdbc.queryForList("SELECT * FROM orders WHERE order_id = ?", orderId);
    }

    private List<Map<String, Object>> lineRows(UUID id) {
        return jdbc.queryForList("SELECT * FROM order_lines WHERE order_id = ? ORDER BY position", id);
    }

    private List<Map<String, Object>> timeline(UUID id) {
        return jdbc.queryForList("SELECT * FROM order_timeline WHERE order_id = ? ORDER BY version", id);
    }

    private int count(String table, UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE order_id = ?", Integer.class, id);
    }

    private static Instant instant(Object timestamp) {
        return ((java.sql.Timestamp) timestamp).toInstant();
    }

    private List<ConsumerRecord<String, String>> readTopic(String topic, String key) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (found.isEmpty() && System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500)).forEach(record -> {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                });
            }
            return found;
        }
    }
}
