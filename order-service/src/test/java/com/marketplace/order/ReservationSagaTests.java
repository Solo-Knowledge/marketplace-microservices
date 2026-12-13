package com.marketplace.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;

/** Inventory's replies are put straight on {@code inventory-events}, the way inventory-service writes them. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationSagaTests {

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaListenerEndpointRegistry registry;

    @Autowired
    JdbcTemplate jdbcTemplate;

    Orders orders;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
    }

    @Test
    void stockReserved_movesPendingToReserved_deadline15MinutesAhead_andPublishesOrderReserved() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);

        var before = Instant.now();
        var messageId = send("StockReserved", orderId, reserved(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("RESERVED"));

        assertThat(deadline(orderId)).isBetween(before.plus(Duration.ofMinutes(15)),
                Instant.now().plus(Duration.ofMinutes(15)));
        var events = orders.outbox("OrderReserved");
        assertThat(events).hasSize(1);
        assertThat(events.get(0).topic()).isEqualTo("order-events");
        assertThat(events.get(0).key()).isEqualTo(orderId.toString());
        assertThat(events.get(0).<String>read("$.orderId")).isEqualTo(orderId.toString());
        assertThat(events.get(0).<String>read("$.status")).isEqualTo("RESERVED");
        assertThat(processedRows(messageId)).isEqualTo(1);
    }

    @Test
    void stockReserved_flashSaleOrder_hasFiveMinutesToPay() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);
        var saleId = UUID.randomUUID();
        jdbcTemplate.update("UPDATE orders SET flash_sale_id = ? WHERE id = ?", saleId, orderId);

        var now = Instant.now();
        send("StockReserved", orderId, reserved(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("RESERVED"));

        assertThat(deadline(orderId)).isBetween(now.plus(Duration.ofMinutes(5)).minusSeconds(5),
                now.plus(Duration.ofMinutes(5)).plusSeconds(5));
        assertThat(orders.outbox("OrderReserved")).singleElement()
                .satisfies(row -> assertThat(row.<String>read("$.flashSaleId")).isEqualTo(saleId.toString()));
    }

    @Test
    void stockReservationFailed_cancelsAsOutOfStock_andPublishesOrderCancelled() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);

        send("StockReservationFailed", orderId, failed(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("CANCELLED"));

        assertThat(jdbcTemplate.queryForObject("SELECT cancel_reason FROM orders WHERE id = ?", String.class,
                orderId)).isEqualTo("OUT_OF_STOCK");
        var events = orders.outbox("OrderCancelled");
        assertThat(events).hasSize(1);
        assertThat(events.get(0).<String>read("$.orderId")).isEqualTo(orderId.toString());
        assertThat(events.get(0).<String>read("$.cancelReason")).isEqualTo("OUT_OF_STOCK");
        assertThat(orders.outbox("ReleaseStock")).isEmpty();
    }

    @Test
    void stockReserved_sameMessageTwice_appliedOnce() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);
        var messageId = UUID.randomUUID();

        send(messageId, "StockReserved", orderId, reserved(orderId));
        send(messageId, "StockReserved", orderId, reserved(orderId));

        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("RESERVED"));
        await().during(Duration.ofSeconds(2)).atMost(10, TimeUnit.SECONDS).until(() ->
                orders.outbox("OrderReserved").size() == 1 && processedRows(messageId) == 1);
        assertThat(version(orderId)).isEqualTo(1);
    }

    @Test
    void stockReserved_newMessageIdForReservedOrder_leavesDeadlineUnchanged() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);
        send("StockReserved", orderId, reserved(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("RESERVED"));
        var deadline = deadline(orderId);

        var second = send("StockReserved", orderId, reserved(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(second) == 1);

        assertThat(deadline(orderId)).isEqualTo(deadline);
        assertThat(orders.outbox("OrderReserved")).hasSize(1);
        assertThat(version(orderId)).isEqualTo(1);
    }

    @Test
    void stockReserved_forCancelledOrder_isIgnored() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.CANCELLED);

        var messageId = send("StockReserved", orderId, reserved(orderId));
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(messageId) == 1);

        assertThat(status(orderId)).isEqualTo("CANCELLED");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void resultForUnknownOrder_isIgnored() {
        var unknown = UUID.randomUUID();

        var messageId = send("StockReserved", unknown, reserved(unknown));

        // The mark is committed only if the handler returned normally: no exception, so no retry and no DLT.
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(messageId) == 1);
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void repliesPublishedWhileListenerStopped_areProcessedAfterRestart() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);

        registry.stop();
        try {
            send("StockReserved", orderId, reserved(orderId));
            await().during(Duration.ofSeconds(3)).atMost(10, TimeUnit.SECONDS).until(() ->
                    status(orderId).equals("PENDING"));
        } finally {
            registry.start();
        }

        await().atMost(60, TimeUnit.SECONDS).until(() -> status(orderId).equals("RESERVED"));
    }

    // --- helpers

    private static String reserved(UUID orderId) {
        return "{\"orderId\":\"" + orderId + "\"}";
    }

    private static String failed(UUID orderId) {
        return "{\"orderId\":\"" + orderId + "\",\"reason\":\"OUT_OF_STOCK\",\"shortOf\":[\""
                + UUID.randomUUID() + "\"]}";
    }

    private UUID send(String type, UUID orderId, String payload) {
        var messageId = UUID.randomUUID();
        send(messageId, type, orderId, payload);
        return messageId;
    }

    private void send(UUID messageId, String type, UUID orderId, String payload) {
        var record = new ProducerRecord<>("inventory-events", orderId.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(record).join();
    }

    private String status(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    private long version(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id = ?", Long.class, orderId);
    }

    private Instant deadline(UUID orderId) {
        return jdbcTemplate.queryForObject("SELECT payment_deadline FROM orders WHERE id = ?",
                java.time.OffsetDateTime.class, orderId).toInstant();
    }

    private Integer processedRows(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }
}
