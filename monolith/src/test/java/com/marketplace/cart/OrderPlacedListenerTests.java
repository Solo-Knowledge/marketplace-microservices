package com.marketplace.cart;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;

import com.marketplace.TestcontainersConfiguration;
import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Records for one order share a key, so they land on one partition and are handled in the order they were sent.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderPlacedListenerTests {

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    CartApi cartApi;

    @Autowired
    KafkaContainer kafkaContainer;

    String p1;
    String p2;
    String p3;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE products, shops, cart_items");
        String shopId = createdId(mvc.post().uri("/api/shops").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Shop\",\"slug\":\"listener-shop\"}").exchange());
        p1 = createProduct(shopId, "P1");
        p2 = createProduct(shopId, "P2");
        p3 = createProduct(shopId, "P3");
    }

    @Test
    void orderPlaced_removesOrderedProductsFromThatBuyersCartOnly() {
        putItem("b1", p1);
        putItem("b1", p2);
        putItem("b1", p3);
        putItem("b2", p1);

        UUID id = send("order-1", "OrderPlaced", orderPlaced("b1", p1, p2));

        await().atMost(WAIT).until(() -> processed(id));
        assertThat(productsOf("b1")).containsExactly(UUID.fromString(p3));
        assertThat(productsOf("b2")).containsExactly(UUID.fromString(p1));
    }

    @Test
    void orderPlaced_sameMessageAgain_afterBuyerReAdded_keepsTheNewLine() {
        putItem("b1", p1);
        UUID id = send("order-2", "OrderPlaced", orderPlaced("b1", p1));
        await().atMost(WAIT).until(() -> processed(id));
        assertThat(productsOf("b1")).isEmpty();

        putItem("b1", p1);
        resend("order-2", id, "OrderPlaced", orderPlaced("b1", p1));
        // A later message on the same partition has been handled, so the redelivery was too.
        UUID marker = send("order-2", "OrderPlaced", orderPlaced("nobody", p3));
        await().atMost(WAIT).until(() -> processed(marker));

        assertThat(productsOf("b1")).containsExactly(UUID.fromString(p1));
    }

    @Test
    void otherOrderEventTypes_areIgnored() {
        putItem("b1", p1);

        UUID ignored = send("order-3", "OrderCancelled", orderPlaced("b1", p1));
        UUID marker = send("order-3", "OrderPlaced", orderPlaced("nobody", p3));
        await().atMost(WAIT).until(() -> processed(marker));

        assertThat(processed(ignored)).isFalse();
        assertThat(productsOf("b1")).containsExactly(UUID.fromString(p1));
    }

    // Like the other services' listeners: a message missing what the work needs is dead-lettered at once
    // as invalid, not retried, and not silently marked processed.
    @Test
    void orderPlaced_withoutBuyerId_isDeadLetteredAsInvalid() {
        putItem("b1", p1);

        UUID id = send("order-4", "OrderPlaced", "{\"orderId\":\"o\",\"lines\":[{\"productId\":\"%s\"}]}"
                .formatted(p1));

        assertThat(deadLetterReason(id)).contains("InvalidMessageException");
        assertThat(processed(id)).isFalse();
        assertThat(productsOf("b1")).containsExactly(UUID.fromString(p1));
    }

    @Test
    void orderPlaced_withoutLines_isDeadLetteredAsInvalid() {
        UUID id = send("order-5", "OrderPlaced", "{\"orderId\":\"o\",\"buyerId\":\"b1\"}");

        assertThat(deadLetterReason(id)).contains("InvalidMessageException");
        assertThat(processed(id)).isFalse();
    }

    /** The exception headers of the dead-lettered copy of the message, joined; fails if none arrives. */
    private String deadLetterReason(UUID messageId) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafkaContainer.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of("order-events-dlt"));
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500))) {
                    Header id = record.headers().lastHeader(MessageHeaderNames.MESSAGE_ID);
                    if (id != null && messageId.toString().equals(new String(id.value(), StandardCharsets.UTF_8))) {
                        StringBuilder reason = new StringBuilder();
                        for (Header header : record.headers()) {
                            if (header.key().startsWith("kafka_dlt-exception")) {
                                reason.append(header.key()).append('=')
                                        .append(new String(header.value(), StandardCharsets.UTF_8)).append('\n');
                            }
                        }
                        return reason.toString();
                    }
                }
            }
        }
        throw new AssertionError("message " + messageId + " never reached order-events-dlt");
    }

    private static String orderPlaced(String buyerId, String... productIds) {
        String lines = String.join(",", java.util.Arrays.stream(productIds)
                .map(id -> "{\"productId\":\"%s\",\"quantity\":1,\"extra\":true}".formatted(id)).toList());
        return "{\"orderId\":\"o\",\"buyerId\":\"%s\",\"lines\":[%s]}".formatted(buyerId, lines);
    }

    private UUID send(String key, String type, String payload) {
        UUID id = UUID.randomUUID();
        resend(key, id, type, payload);
        return id;
    }

    private void resend(String key, UUID id, String type, String payload) {
        var record = new ProducerRecord<>("order-events", key, payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                id.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE,
                type.getBytes(StandardCharsets.UTF_8)));
        kafka.send(record).join();
    }

    private boolean processed(UUID id) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, id) == 1;
    }

    private List<UUID> productsOf(String buyerId) {
        return cartApi.linesOf(buyerId).stream().map(CartLine::productId).toList();
    }

    private void putItem(String buyerId, String productId) {
        assertThat(mvc.put().uri("/api/cart/items/{id}", productId).with(buyer(buyerId))
                .contentType(APPLICATION_JSON).content("{\"quantity\":1}").exchange()).hasStatusOk();
    }

    private String createProduct(String shopId, String name) {
        return createdId(mvc.post().uri("/api/products").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"shopId\":\"%s\",\"name\":\"%s\",\"price\":2.50}".formatted(shopId, name)).exchange());
    }

    private static String createdId(MvcTestResult result) {
        assertThat(result).hasStatus(HttpStatus.CREATED);
        var location = result.getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }
}
