package com.marketplace.order;

import static com.marketplace.order.TestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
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

/** shipping-service's events come in on {@code shipping-events}; an order only moves forward. */
@SpringBootTest(properties = "marketplace.order.deadline-check-interval=1h")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ShippingSagaTests {

    private static final String CODE = "MP0000000001";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JdbcTemplate jdbcTemplate;

    Orders orders;
    ShipmentEvents shipments;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
        shipments = new ShipmentEvents(kafkaTemplate);
    }

    @Test
    void dispatched_movesToShipping_withTrackingCode_andPublishesOrderShipped() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.SELLER_CONFIRMED);

        var messageId = shipments.dispatched(orderId, CODE);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("SHIPPING"));

        assertThat(trackingCode(orderId)).isEqualTo(CODE);
        var shipped = orders.outbox("OrderShipped");
        assertThat(shipped).hasSize(1);
        assertThat(shipped.get(0).topic()).isEqualTo("order-events");
        assertThat(shipped.get(0).key()).isEqualTo(orderId.toString());
        assertThat(shipped.get(0).<String>read("$.status")).isEqualTo("SHIPPING");
        assertThat(shipped.get(0).<String>read("$.trackingCode")).isEqualTo(CODE);
        assertThat(processedRows(messageId)).isEqualTo(1);
    }

    @Test
    void delivered_fromShipping_movesToDelivered_andPublishesOrderDelivered() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.SELLER_CONFIRMED);
        shipments.dispatched(orderId, CODE);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("SHIPPING"));

        shipments.delivered(orderId, CODE);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("DELIVERED"));

        assertThat(trackingCode(orderId)).isEqualTo(CODE);
        var delivered = orders.outbox("OrderDelivered");
        assertThat(delivered).hasSize(1);
        assertThat(delivered.get(0).topic()).isEqualTo("order-events");
        assertThat(delivered.get(0).<String>read("$.status")).isEqualTo("DELIVERED");
        assertThat(delivered.get(0).<String>read("$.trackingCode")).isEqualTo(CODE);
    }

    @Test
    void deliveredBeforeDispatched_endsDelivered() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.SELLER_CONFIRMED);

        shipments.delivered(orderId, CODE);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("DELIVERED"));
        assertThat(trackingCode(orderId)).isEqualTo(CODE);

        var late = shipments.dispatched(orderId, CODE);
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(late) == 1);

        assertThat(status(orderId)).isEqualTo("DELIVERED");
        assertThat(orders.outbox("OrderDelivered")).hasSize(1);
        assertThat(orders.outbox("OrderShipped")).isEmpty();
        assertThat(deadLettered(orderId)).isEmpty();
    }

    @Test
    void shipmentEventForUnknownOrWrongStateOrder_isIgnored() {
        var unknown = UUID.randomUUID();
        var paid = orders.insert("b1", shopId, "s1", OrderStatus.PAID);
        var cancelled = orders.insert("b1", shopId, "s1", OrderStatus.CANCELLED);

        var m1 = shipments.dispatched(unknown, CODE);
        var m2 = shipments.dispatched(paid, CODE);
        var m3 = shipments.dispatched(cancelled, CODE);
        await().atMost(30, TimeUnit.SECONDS).until(() ->
                processedRows(m1) == 1 && processedRows(m2) == 1 && processedRows(m3) == 1);

        assertThat(status(paid)).isEqualTo("PAID");
        assertThat(status(cancelled)).isEqualTo("CANCELLED");
        assertThat(orders.outbox()).isEmpty();
        assertThat(deadLettered(unknown)).isEmpty();
        assertThat(deadLettered(paid)).isEmpty();
        assertThat(deadLettered(cancelled)).isEmpty();
    }

    @Test
    void dispatchedTwice_appliedOnce() {   // K6
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.SELLER_CONFIRMED);
        var messageId = UUID.randomUUID();
        var payload = ShipmentEvents.payload(orderId, CODE);

        shipments.send(messageId, "ShipmentDispatched", orderId, payload);
        shipments.send(messageId, "ShipmentDispatched", orderId, payload);
        var again = shipments.send("ShipmentDispatched", orderId, payload);
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(again) == 1);

        assertThat(status(orderId)).isEqualTo("SHIPPING");
        assertThat(processedRows(messageId)).isEqualTo(1);
        assertThat(orders.outbox("OrderShipped")).hasSize(1);
    }

    @Test
    void malformedShipmentEvent_goesToDlt() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.SELLER_CONFIRMED);

        shipments.send(UUID.randomUUID(), "ShipmentDispatched", orderId, "{\"trackingCode\":\"" + CODE + "\"}");

        assertThat(readTopic("shipping-events-dlt", orderId.toString(), Duration.ofSeconds(30), 1)).hasSize(1);
        assertThat(status(orderId)).isEqualTo("SELLER_CONFIRMED");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void getOrder_showsTrackingCode() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.SELLER_CONFIRMED);
        shipments.dispatched(orderId, CODE);
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("SHIPPING"));

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.trackingCode").isEqualTo(CODE);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SHIPPING");
    }

    // --- helpers

    private String status(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    private String trackingCode(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT tracking_code FROM orders WHERE id = ?", String.class, orderId);
    }

    private Integer processedRows(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }

    /** Waits a little for a dead letter that must not come; a ShipmentDispatched is the last thing written. */
    private List<ConsumerRecord<String, String>> deadLettered(UUID order) {
        return readTopic("shipping-events-dlt", order.toString(), Duration.ofSeconds(3), 1);
    }

    private List<ConsumerRecord<String, String>> readTopic(String topic, String key, Duration wait, int expected) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + wait.toNanos();
            while (found.size() < expected && System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500)).forEach(record -> {
                    if (key.equals(record.key())) {
                        found.add(record);
                    }
                });
            }
            KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1)).forEach(record -> {
                if (key.equals(record.key())) {
                    found.add(record);
                }
            });
            return found;
        }
    }
}
