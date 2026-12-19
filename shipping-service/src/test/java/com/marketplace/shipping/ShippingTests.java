package com.marketplace.shipping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// The job polls once an hour, so the tests decide when it runs.
@SpringBootTest(properties = {
        "marketplace.shipping.poll-interval=1h",
        "marketplace.shipping.dispatch-delay=1h",
        "marketplace.shipping.delivery-delay=1h",
        "marketplace.kafka.retry-interval=100ms"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ShippingTests {

    static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    ShipmentJob job;

    @Autowired
    JsonMapper json;

    @Autowired
    MockMvcTester mvc;

    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // Ids are random, so what other tests left on the topics cannot be mistaken for this test's.
        jdbcTemplate.execute("TRUNCATE shipments");
    }

    @Test
    void sellerConfirmed_createsScheduledShipment_dueAfterTheDispatchDelay() {
        send(UUID.randomUUID(), "OrderSellerConfirmed", snapshot(orderId));

        await().atMost(30, TimeUnit.SECONDS).until(() -> shipmentRows(orderId) == 1);

        var row = jdbcTemplate.queryForMap("SELECT * FROM shipments WHERE order_id = ?", orderId);
        assertThat(row).containsEntry("status", "SCHEDULED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT dispatch_at BETWEEN now() + interval '59 minutes' AND now() + interval '61 minutes'
                FROM shipments WHERE order_id = ?
                """, Boolean.class, orderId)).isTrue();
        assertThat(eventsFor(orderId, 0)).isEmpty();
    }

    @Test
    void otherOrderEvents_areIgnored() {
        send(UUID.randomUUID(), "OrderPaid", snapshot(orderId));
        send(UUID.randomUUID(), "OrderPlaced", snapshot(orderId));
        // A marker sent after them: once it is processed, the others have been seen.
        var marker = UUID.randomUUID();
        send(UUID.randomUUID(), "OrderSellerConfirmed", snapshot(marker));
        await().atMost(30, TimeUnit.SECONDS).until(() -> shipmentRows(marker) == 1);

        assertThat(shipmentRows(orderId)).isZero();
    }

    @Test
    void dueShipment_isDispatched_thenDelivered() {
        send(UUID.randomUUID(), "OrderSellerConfirmed", snapshot(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> shipmentRows(orderId) == 1);
        jdbcTemplate.update("UPDATE shipments SET dispatch_at = now() WHERE order_id = ?", orderId);

        assertThat(job.runDue()).isEqualTo(1);

        var row = jdbcTemplate.queryForMap("SELECT * FROM shipments WHERE order_id = ?", orderId);
        assertThat(row).containsEntry("status", "IN_TRANSIT");
        String code = (String) row.get("tracking_code");
        assertThat(code).matches("^MP[0-9A-F]{10}$");
        assertThat(row.get("deliver_at")).isNotNull();
        var dispatched = eventsFor(orderId, 1);
        assertThat(dispatched).hasSize(1);
        assertThat(dispatched.get(0).type()).isEqualTo("ShipmentDispatched");
        assertThat(dispatched.get(0).body().get("trackingCode").asString()).isEqualTo(code);
        assertThat(dispatched.get(0).body().get("orderId").asString()).isEqualTo(orderId.toString());

        jdbcTemplate.update("UPDATE shipments SET deliver_at = now() WHERE order_id = ?", orderId);

        assertThat(job.runDue()).isEqualTo(1);

        assertThat(status(orderId)).isEqualTo("DELIVERED");
        var all = eventsFor(orderId, 2);
        assertThat(all).hasSize(2);
        assertThat(all.get(1).type()).isEqualTo("ShipmentDelivered");
        assertThat(all.get(1).body().get("trackingCode").asString()).isEqualTo(code);
    }

    @Test
    void confirmedOrder_isDispatchedAndDeliveredInItsTrace() {
        send(UUID.randomUUID(), "OrderSellerConfirmed", snapshot(orderId), orderId,
                "00-" + TRACE_ID + "-b7ad6b7169203331-01");
        await().atMost(30, TimeUnit.SECONDS).until(() -> shipmentRows(orderId) == 1);
        jdbcTemplate.update("UPDATE shipments SET dispatch_at = now() WHERE order_id = ?", orderId);
        assertThat(job.runDue()).isEqualTo(1);
        jdbcTemplate.update("UPDATE shipments SET deliver_at = now() WHERE order_id = ?", orderId);
        assertThat(job.runDue()).isEqualTo(1);

        assertThat(outboxTraceContext("ShipmentDispatched")).contains(TRACE_ID);
        assertThat(outboxTraceContext("ShipmentDelivered")).contains(TRACE_ID);
    }

    @Test
    void shipmentWithoutTrace_isStillDelivered() {
        jdbcTemplate.update("INSERT INTO shipments (order_id, status, dispatch_at) VALUES (?, 'SCHEDULED', now())",
                orderId);
        assertThat(job.runDue()).isEqualTo(1);
        jdbcTemplate.update("UPDATE shipments SET deliver_at = now() WHERE order_id = ?", orderId);

        assertThat(job.runDue()).isEqualTo(1);

        assertThat(status(orderId)).isEqualTo("DELIVERED");
        assertThat(outboxTraceContext("ShipmentDelivered")).isNull();
    }

    @Test
    void sellerConfirmedTwiceUnderNewMessageIds_createsOneShipment() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        send(first, "OrderSellerConfirmed", snapshot(orderId));
        send(second, "OrderSellerConfirmed", snapshot(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(first) == 1 && processedRows(second) == 1);
        jdbcTemplate.update("UPDATE shipments SET dispatch_at = now() WHERE order_id = ?", orderId);

        job.runDue();

        assertThat(shipmentRows(orderId)).isEqualTo(1);
        assertThat(eventsFor(orderId, 1)).hasSize(1);
    }

    @Test
    void dispatchJob_twoRunnersAtOnce_publishOnce() throws Exception {
        List<UUID> orders = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            var id = UUID.randomUUID();
            orders.add(id);
            jdbcTemplate.update("INSERT INTO shipments (order_id, status, dispatch_at) VALUES (?, 'SCHEDULED', now())",
                    id);
        }
        var start = new CountDownLatch(1);
        CompletableFuture<Integer> a = CompletableFuture.supplyAsync(() -> runAfter(start));
        CompletableFuture<Integer> b = CompletableFuture.supplyAsync(() -> runAfter(start));
        start.countDown();

        assertThat(a.get(60, TimeUnit.SECONDS) + b.get(60, TimeUnit.SECONDS)).isEqualTo(20);

        Set<String> keys = orders.stream().map(UUID::toString).collect(Collectors.toSet());
        var found = readTopic("shipping-events", keys, Duration.ofSeconds(30), 20);
        assertThat(found).hasSize(20);
        assertThat(found.stream().map(ConsumerRecord::key).collect(Collectors.toSet())).isEqualTo(keys);
    }

    @Test
    void malformedOrderEvent_goesToDlt() {
        send(UUID.randomUUID(), "OrderSellerConfirmed", "{\"orderId\":null,\"buyerId\":\"buyer-1\"}", orderId);

        assertThat(readTopic("order-events-dlt", Set.of(orderId.toString()), Duration.ofSeconds(30), 1)).hasSize(1);
        assertThat(shipmentRows(orderId)).isZero();
    }

    @Test
    void health_isOpen_andNothingElseIs() {
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/info")).hasStatus(403);
        assertThat(mvc.get().uri("/shipments")).hasStatus(403);
    }

    // --- helpers

    record Event(String type, JsonNode body) {
    }

    private int runAfter(CountDownLatch start) {
        try {
            start.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return job.runDue();
    }

    /** A full order snapshot, as order-service publishes it: the service must ignore what it does not read. */
    private static String snapshot(UUID order) {
        return "{\"orderId\":\"" + order + "\",\"checkoutId\":\"" + UUID.randomUUID()
                + "\",\"buyerId\":\"buyer-1\",\"shopId\":\"" + UUID.randomUUID()
                + "\",\"shopName\":\"Cửa hàng\",\"sellerId\":\"seller-1\",\"status\":\"SELLER_CONFIRMED\","
                + "\"total\":25.00,\"trackingCode\":null,\"unknownFutureField\":{\"a\":1},"
                + "\"lines\":[{\"productId\":\"" + UUID.randomUUID() + "\",\"name\":\"Áo\",\"quantity\":2}]}";
    }

    private void send(UUID messageId, String type, String payload) {
        send(messageId, type, payload, UUID.fromString(json.readTree(payload).get("orderId").asString()));
    }

    private void send(UUID messageId, String type, String payload, UUID key) {
        send(messageId, type, payload, key, null);
    }

    private void send(UUID messageId, String type, String payload, UUID key, String traceparent) {
        var record = new ProducerRecord<>("order-events", key.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        if (traceparent != null) {
            record.headers().add(new RecordHeader("traceparent", traceparent.getBytes(StandardCharsets.UTF_8)));
        }
        kafkaTemplate.send(record).join();
    }

    private String outboxTraceContext(String type) {
        return jdbcTemplate.queryForObject("SELECT tracingspancontext FROM outbox WHERE aggregateid = ? AND type = ?",
                String.class, orderId.toString(), type);
    }

    private Integer shipmentRows(UUID id) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM shipments WHERE order_id = ?", Integer.class, id);
    }

    private Integer processedRows(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }

    private String status(UUID id) {
        return jdbcTemplate.queryForObject("SELECT status FROM shipments WHERE order_id = ?", String.class, id);
    }

    /** Waits for {@code expected} events for the order, then lingers to catch extra ones. */
    private List<Event> eventsFor(UUID order, int expected) {
        return readTopic("shipping-events", Set.of(order.toString()), Duration.ofSeconds(expected == 0 ? 2 : 30),
                expected).stream()
                .map(record -> new Event(
                        new String(record.headers().lastHeader(MessageHeaderNames.MESSAGE_TYPE).value(),
                                StandardCharsets.UTF_8),
                        json.readTree(record.value())))
                .toList();
    }

    private List<ConsumerRecord<String, String>> readTopic(String topic, Set<String> keys, Duration wait,
                                                           int expected) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + wait.toNanos();
            while ((found.size() < expected || expected == 0) && System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500)).forEach(record -> {
                    if (keys.contains(record.key())) {
                        found.add(record);
                    }
                });
            }
            // Drain what is already there, to catch a duplicate.
            KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1)).forEach(record -> {
                if (keys.contains(record.key())) {
                    found.add(record);
                }
            });
            return found;
        }
    }
}
