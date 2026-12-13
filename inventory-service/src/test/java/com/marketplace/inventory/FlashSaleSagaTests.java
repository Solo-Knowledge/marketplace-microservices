package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.marketplace.common.error.ConflictException;
import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The order saga's stock commands for a flash sale order, sent over Kafka like {@link InventoryCommandTests}. */
@SpringBootTest(properties = {
        TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.kafka.retry-interval=100ms",
        "marketplace.kafka.transient-initial=100ms",
        "spring.datasource.hikari.connection-timeout=1000",
        "spring.datasource.hikari.data-source-properties.socketTimeout=2",
        "spring.datasource.hikari.data-source-properties.connectTimeout=1"
})
@Import(TestcontainersConfiguration.class)
class FlashSaleSagaTests {

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    FlashSaleRepository saleRepository;

    @Autowired
    FlashSaleClaims claims;

    @Autowired
    ClaimStrategy strategy;

    @Autowired
    StringRedisTemplate redis;

    FlashSales sales;
    UUID productId;
    FlashSale sale;
    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        sales = new FlashSales(jdbc, saleRepository);
        productId = sales.stockedProduct(50);
        sale = sales.openSale(productId, 10);
    }

    @Test
    void reserveFlashOrder_takesFromTheSale_notFromAvailable() {
        claims.claim(sale.getId(), "b1");

        send("ReserveStock", orderId, reserveFlash(orderId, "b1", line(productId, 1)));

        assertThat(repliesFor(orderId, 1)).singleElement().extracting(Reply::type).isEqualTo("StockReserved");
        assertStock(40, 1);
        assertThat(remaining()).isEqualTo(9);
        assertThat(claimState("b1")).isEqualTo("U");
        assertThat(jdbc.queryForMap("SELECT flash_sale_id, buyer_id FROM reservations WHERE order_id = ?", orderId))
                .containsEntry("flash_sale_id", sale.getId()).containsEntry("buyer_id", "b1");
    }

    @Test
    void reserveFlashOrder_saleEmpty_isOutOfStock_andTheClaimIsUsed() {
        claims.claim(sale.getId(), "b1");
        jdbc.update("UPDATE flash_sales SET remaining = 0 WHERE id = ?", sale.getId());

        send("ReserveStock", orderId, reserveFlash(orderId, "b1", line(productId, 1)));

        var replies = repliesFor(orderId, 1);
        assertThat(replies).hasSize(1);
        assertThat(replies.get(0).type()).isEqualTo("StockReservationFailed");
        assertThat(replies.get(0).body().get("reason").asString()).isEqualTo("OUT_OF_STOCK");
        assertThat(replies.get(0).body().get("shortOf").valueStream().map(JsonNode::asString).toList())
                .containsExactly(productId.toString());
        assertStock(40, 0);
        assertThat(remaining()).isZero();
        assertThat(claimState("b1")).isEqualTo("U");
        // USED: claiming again succeeds without taking a slot.
        claims.claim(sale.getId(), "b1");
        assertThat(counter()).isEqualTo(9);
    }

    @Test
    void commitFlashOrder_sellsTheUnit() {
        reserveFlashOrder("b1");

        send("CommitStock", orderId, "{\"orderId\":\"" + orderId + "\"}");

        await().atMost(30, TimeUnit.SECONDS).until(() -> status().equals("COMMITTED"));
        assertStock(40, 0);
        assertThat(remaining()).isEqualTo(9);
    }

    @Test
    void releaseWhileOpen_reopensTheSlot() {
        reserveFlashOrder("b1");
        assertThat(counter()).isEqualTo(9);

        send("ReleaseStock", orderId, "{\"orderId\":\"" + orderId + "\"}");

        await().atMost(30, TimeUnit.SECONDS).until(() -> status().equals("RELEASED"));
        assertThat(remaining()).isEqualTo(10);
        assertStock(40, 0);
        assertThat(counter()).isEqualTo(10);
        assertThatThrownBy(() -> claims.claim(sale.getId(), "b1"))
                .isInstanceOfSatisfying(ConflictException.class,
                        ex -> assertThat(ex.code()).isEqualTo(FlashSaleClaims.ALREADY_USED));
        claims.claim(sale.getId(), "b2");
        assertThat(counter()).isEqualTo(9);
    }

    @Test
    void releaseAfterEnd_returnsToAvailable() {
        reserveFlashOrder("b1");
        // The sale ends; the clock job gives the 9 unclaimed units back to available.
        jdbc.update("UPDATE flash_sales SET ends_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusMillis(1)), sale.getId());
        await().atMost(30, TimeUnit.SECONDS).until(() -> "ENDED".equals(
                jdbc.queryForObject("SELECT status FROM flash_sales WHERE id = ?", String.class, sale.getId())));
        assertStock(49, 1);

        send("ReleaseStock", orderId, "{\"orderId\":\"" + orderId + "\"}");

        await().atMost(30, TimeUnit.SECONDS).until(() -> status().equals("RELEASED"));
        assertStock(50, 0);
        assertThat(remaining()).isZero();
    }

    @Test
    void releaseTwice_reopensOnce() {
        reserveFlashOrder("b1");
        var payload = "{\"orderId\":\"" + orderId + "\"}";
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();

        send(first, "ReleaseStock", orderId, payload);
        send(second, "ReleaseStock", orderId, payload);

        await().atMost(30, TimeUnit.SECONDS).until(() -> processedRows(first) == 1 && processedRows(second) == 1);
        assertThat(status()).isEqualTo("RELEASED");
        assertThat(remaining()).isEqualTo(10);
        assertStock(40, 0);
        assertThat(counter()).isEqualTo(10);
    }

    @Test
    void reserveForAReturnedClaim_isStillBoundByRemaining() {
        claims.claim(sale.getId(), "b1");
        assertThat(strategy.returnExpired(sale.getId(), Instant.now().plusSeconds(1))).isEqualTo(1);
        assertThat(counter()).isEqualTo(10);

        // The order came in late (spec 7.3): PostgreSQL's remaining decides, not the claim.
        send("ReserveStock", orderId, reserveFlash(orderId, "b1", line(productId, 1)));

        assertThat(repliesFor(orderId, 1)).singleElement().extracting(Reply::type).isEqualTo("StockReserved");
        assertThat(remaining()).isEqualTo(9);
        assertStock(40, 1);
        assertThat(claimState("b1")).isEqualTo("R");
    }

    @Test
    void reserveFlashOrder_withTwoLines_isInvalid() {
        claims.claim(sale.getId(), "b1");

        send("ReserveStock", orderId, reserveFlash(orderId, "b1", line(productId, 1), line(productId, 1)));

        assertThat(deadLettered(orderId, Duration.ofSeconds(30))).hasSize(1);
        assertThat(repliesFor(orderId, 0)).isEmpty();
        assertUntouched();
    }

    @Test
    void reserveFlashOrder_withQuantityTwo_isInvalid() {
        send("ReserveStock", orderId, reserveFlash(orderId, "b1", line(productId, 2)));

        assertThat(deadLettered(orderId, Duration.ofSeconds(30))).hasSize(1);
        assertUntouched();
    }

    @Test
    void reserveFlashOrder_withoutBuyer_isInvalid() {
        send("ReserveStock", orderId, "{\"orderId\":\"" + orderId + "\",\"flashSaleId\":\"" + sale.getId()
                + "\",\"lines\":[" + line(productId, 1) + "]}");

        assertThat(deadLettered(orderId, Duration.ofSeconds(30))).hasSize(1);
        assertUntouched();
    }

    @Test
    void reserveFlashOrder_forAnotherProduct_isInvalid() {
        UUID other = sales.stockedProduct(5);

        send("ReserveStock", orderId, reserveFlash(orderId, "b1", line(other, 1)));

        assertThat(deadLettered(orderId, Duration.ofSeconds(30))).hasSize(1);
        assertUntouched();
        assertThat(jdbc.queryForObject("SELECT available FROM stock_items WHERE product_id = ?", Integer.class,
                other)).isEqualTo(5);
    }

    // --- helpers

    record Reply(String type, JsonNode body) {
    }

    private void reserveFlashOrder(String buyerId) {
        claims.claim(sale.getId(), buyerId);
        send("ReserveStock", orderId, reserveFlash(orderId, buyerId, line(productId, 1)));
        assertThat(repliesFor(orderId, 1)).singleElement().extracting(Reply::type).isEqualTo("StockReserved");
        assertStock(40, 1);
        assertThat(remaining()).isEqualTo(9);
    }

    private void assertUntouched() {
        assertStock(40, 0);
        assertThat(remaining()).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reservations WHERE order_id = ?", Integer.class,
                orderId)).isZero();
    }

    private static String line(UUID product, int quantity) {
        return "{\"productId\":\"" + product + "\",\"quantity\":" + quantity + "}";
    }

    private String reserveFlash(UUID order, String buyerId, String... lines) {
        return "{\"orderId\":\"" + order + "\",\"flashSaleId\":\"" + sale.getId() + "\",\"buyerId\":\"" + buyerId
                + "\",\"lines\":[" + String.join(",", lines) + "]}";
    }

    private int remaining() {
        return jdbc.queryForObject("SELECT remaining FROM flash_sales WHERE id = ?", Integer.class, sale.getId());
    }

    private int counter() {
        return strategy.counter(sale.getId()).orElseThrow();
    }

    private String claimState(String buyerId) {
        return (String) redis.opsForHash().get("inventory:flash-sale:" + sale.getId() + ":claims", buyerId);
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM reservations WHERE order_id = ?", String.class, orderId);
    }

    private Integer processedRows(UUID messageId) {
        return jdbc.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }

    private void assertStock(int available, int reserved) {
        var row = jdbc.queryForMap("SELECT available, reserved FROM stock_items WHERE product_id = ?", productId);
        assertThat(row).containsEntry("available", available).containsEntry("reserved", reserved);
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
            // Drain what is already there, to catch a duplicate.
            KafkaTestUtils.getRecords(consumer, Duration.ofSeconds(1)).forEach(record -> {
                if (key.equals(record.key())) {
                    found.add(record);
                }
            });
            return found;
        }
    }
}
