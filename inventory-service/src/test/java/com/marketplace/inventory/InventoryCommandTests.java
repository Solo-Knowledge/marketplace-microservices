package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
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
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.kafka.retry-interval=100ms",
        "marketplace.kafka.transient-initial=100ms",
        "spring.datasource.hikari.connection-timeout=1000",
        // A paused database must fail queries on pooled connections instead of hanging them (pgjdbc: seconds).
        "spring.datasource.hikari.data-source-properties.socketTimeout=2",
        "spring.datasource.hikari.data-source-properties.connectTimeout=1"
})
@Import(TestcontainersConfiguration.class)
class InventoryCommandTests {

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    PostgreSQLContainer postgres;

    @Autowired
    ReservationService inventory;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    JsonMapper json;

    final UUID productA = UUID.randomUUID();
    final UUID productB = UUID.randomUUID();
    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // Orders are random, so what other tests left on the topics cannot be mistaken for this test's.
        jdbcTemplate.execute("TRUNCATE stock_items, reservations, released_orders");
        stock(productA, 5);
        stock(productB, 1);
    }

    @Test
    void reserveStock_enough_reservesAndRepliesStockReserved() {
        send("ReserveStock", orderId, reserve(orderId, line(productA, 2)));

        var replies = repliesFor(orderId, 1);

        assertThat(replies).hasSize(1);
        assertThat(replies.get(0).type()).isEqualTo("StockReserved");
        assertThat(replies.get(0).body().get("orderId").asString()).isEqualTo(orderId.toString());
        assertStock(productA, 3, 2);
    }

    @Test
    void reserveStock_short_repliesStockReservationFailedWithShortOf_andHoldsNothing() {
        send("ReserveStock", orderId, reserve(orderId, line(productA, 2), line(productB, 2)));

        var replies = repliesFor(orderId, 1);

        assertThat(replies).hasSize(1);
        assertThat(replies.get(0).type()).isEqualTo("StockReservationFailed");
        assertThat(replies.get(0).body().get("reason").asString()).isEqualTo("OUT_OF_STOCK");
        assertThat(replies.get(0).body().get("shortOf").valueStream().map(JsonNode::asString).toList())
                .containsExactly(productB.toString());
        assertStock(productA, 5, 0);
        assertStock(productB, 1, 0);
    }

    @Test
    void reserveStock_sameMessageTwice_reservesOnceAndRepliesOnce() {
        var messageId = UUID.randomUUID();
        var payload = reserve(orderId, line(productA, 2));
        send(messageId, "ReserveStock", orderId, payload);
        send(messageId, "ReserveStock", orderId, payload);

        // A reply is on the topic only after the command ran; the duplicate is then skipped.
        assertThat(repliesFor(orderId, 1)).hasSize(1);
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(messageId) == 1);
        assertThat(repliesFor(orderId, 1)).hasSize(1);
        assertStock(productA, 3, 2);
    }

    @Test
    void reserveStock_sameOrderWithNewMessageId_reservesOnce() {
        var payload = reserve(orderId, line(productA, 2));
        send("ReserveStock", orderId, payload);
        send("ReserveStock", orderId, payload);

        // Both are processed (two ids); the second finds the reservation and only repeats the reply.
        assertThat(repliesFor(orderId, 2)).hasSize(2).allMatch(reply -> reply.type().equals("StockReserved"));
        assertStock(productA, 3, 2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM reservations WHERE order_id = ?",
                Integer.class, orderId)).isEqualTo(1);
    }

    @Test
    void commitStock_turnsReservationIntoSale() {
        reserveDirectly(orderId, productA, 2);

        send("CommitStock", orderId, "{\"orderId\":\"" + orderId + "\"}");

        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("COMMITTED"));
        assertStock(productA, 3, 0);
    }

    @Test
    void commitStock_databaseDown_isRetriedUntilCommitted() {
        reserveDirectly(orderId, productA, 2);

        sendWhileDatabaseDown("CommitStock", orderId, "{\"orderId\":\"" + orderId + "\"}");

        await().atMost(60, TimeUnit.SECONDS).until(() -> status(orderId).equals("COMMITTED"));
        assertStock(productA, 3, 0);
        assertThat(deadLettered(orderId, Duration.ofSeconds(2))).isEmpty();
    }

    @Test
    void releaseStock_returnsStockAndIsIdempotent() {
        reserveDirectly(orderId, productA, 2);
        var messageId = UUID.randomUUID();
        var payload = "{\"orderId\":\"" + orderId + "\"}";

        var otherMessageId = UUID.randomUUID();

        send(messageId, "ReleaseStock", orderId, payload);
        send(messageId, "ReleaseStock", orderId, payload);
        send(otherMessageId, "ReleaseStock", orderId, payload);

        await().atMost(30, TimeUnit.SECONDS).until(() -> status(orderId).equals("RELEASED"));
        // Counted per id: the context is shared with other test classes, whose messages are in the table too.
        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(messageId) == 1
                && processedRows(otherMessageId) == 1);
        assertStock(productA, 5, 0);
    }

    @Test
    void releaseStock_databaseDown_isRetriedUntilReleased() {
        reserveDirectly(orderId, productA, 2);

        sendWhileDatabaseDown("ReleaseStock", orderId, "{\"orderId\":\"" + orderId + "\"}");

        await().atMost(60, TimeUnit.SECONDS).until(() -> status(orderId).equals("RELEASED"));
        assertStock(productA, 5, 0);
        assertThat(deadLettered(orderId, Duration.ofSeconds(2))).isEmpty();
    }

    @Test
    void commandForUnknownOrder_isIgnored() {
        var unknown = UUID.randomUUID();
        var commit = UUID.randomUUID();
        var release = UUID.randomUUID();
        var payload = "{\"orderId\":\"" + unknown + "\"}";

        send(commit, "CommitStock", unknown, payload);
        send(release, "ReleaseStock", unknown, payload);

        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(commit) == 1 && processedRows(release) == 1);
        assertThat(deadLettered(unknown, Duration.ofSeconds(2))).isEmpty();
        assertThat(repliesFor(unknown, 0)).isEmpty();
        assertStock(productA, 5, 0);
    }

    @Test
    void malformedCommand_goesToDlt() {
        // ReserveStock without lines.
        send("ReserveStock", orderId, "{\"orderId\":\"" + orderId + "\"}");

        assertThat(deadLettered(orderId, Duration.ofSeconds(30))).hasSize(1);
        assertThat(repliesFor(orderId, 0)).isEmpty();
        assertStock(productA, 5, 0);
    }

    // --- helpers

    record Reply(String type, JsonNode body) {
    }

    private static String line(UUID productId, int quantity) {
        return "{\"productId\":\"" + productId + "\",\"quantity\":" + quantity + "}";
    }

    private static String reserve(UUID order, String... lines) {
        return "{\"orderId\":\"" + order + "\",\"lines\":[" + String.join(",", lines) + "]}";
    }

    private void send(String type, UUID order, String payload) {
        send(UUID.randomUUID(), type, order, payload);
    }

    private void send(UUID messageId, String type, UUID order, String payload) {
        var record = new ProducerRecord<>("inventory-commands", order.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(record).join();
    }

    private void sendWhileDatabaseDown(String type, UUID order, String payload) {
        // Make sure the pool holds a live connection, so the outage hits a pooled connection too.
        jdbcTemplate.queryForObject("SELECT 1", Integer.class);
        postgres.getDockerClient().pauseContainerCmd(postgres.getContainerId()).exec();
        try {
            send(type, order, payload);
            // Long enough for the listener to try, and fail on the dead database, more than once.
            sleep(Duration.ofSeconds(6));
        } finally {
            postgres.getDockerClient().unpauseContainerCmd(postgres.getContainerId()).exec();
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private void reserveDirectly(UUID order, UUID product, int quantity) {
        transactions.executeWithoutResult(status ->
                inventory.reserve(order, List.of(new ReservationLine(product, quantity))));
    }

    private String status(UUID order) {
        return jdbcTemplate.queryForObject("SELECT status FROM reservations WHERE order_id = ?", String.class, order);
    }

    private Integer processedRows(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }

    private void stock(UUID productId, int available) {
        jdbcTemplate.update("INSERT INTO stock_items VALUES (?, ?, ?, 0, 0, now())",
                productId, UUID.randomUUID(), available);
    }

    private void assertStock(UUID productId, int available, int reserved) {
        var row = jdbcTemplate.queryForMap("SELECT available, reserved FROM stock_items WHERE product_id = ?",
                productId);
        assertThat(row).containsEntry("available", available).containsEntry("reserved", reserved);
    }

    /** Waits for {@code expected} replies for the order, then lingers to catch extra ones. */
    private List<Reply> repliesFor(UUID order, int expected) {
        var found = readTopic("inventory-events", order.toString(), expected == 0 ? Duration.ofSeconds(3)
                : Duration.ofSeconds(30), expected);
        return found.stream().map(record -> {
            var type = new String(record.headers().lastHeader(MessageHeaderNames.MESSAGE_TYPE).value(),
                    StandardCharsets.UTF_8);
            return new Reply(type, json.readTree(record.value()));
        }).toList();
    }

    private List<ConsumerRecord<String, String>> deadLettered(UUID order, Duration wait) {
        return readTopic("inventory-commands-dlt", order.toString(), wait, 1);
    }

    private List<ConsumerRecord<String, String>> readTopic(String topic, String key, Duration wait, int expected) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        Predicate<ConsumerRecord<String, String>> mine = record -> key.equals(record.key());
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + wait.toNanos();
            while (found.size() < expected && System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500)).forEach(record -> {
                    if (mine.test(record)) {
                        found.add(record);
                    }
                });
            }
            // Drain what is already there, to catch a duplicate.
            KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1)).forEach(record -> {
                if (mine.test(record)) {
                    found.add(record);
                }
            });
            return found;
        }
    }
}
