package com.marketplace.cart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import com.marketplace.cart.CartStore.StoredLine;
import com.marketplace.common.messaging.MessageHeaderNames;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Records with the same key land on one partition and are handled in the order they were sent; a later record
 * for another buyer, sent with the same key, tells the test the earlier ones have been handled.
 */
@SpringBootTest(properties = {TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD})
@Import(TestcontainersConfiguration.class)
class OrderPlacedListenerTests {

    private static final Duration WAIT = Duration.ofSeconds(30);
    static final UUID P1 = new UUID(0, 1);
    static final UUID P2 = new UUID(0, 2);

    @Autowired
    CartStore store;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    @Qualifier("kafka")
    KafkaContainer kafkaContainer;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    String key = "order-" + UUID.randomUUID();
    String b = "buyer-" + UUID.randomUUID();
    String other = "buyer-" + UUID.randomUUID();

    @Test
    void orderPlaced_removesTheOrderedLinesOfThatBuyerOnly() {
        long version = store.setQuantity(b, P1, 1);
        store.setQuantity(other, P1, 1);

        send(key, "OrderPlaced", orderPlaced(b, version, P1));

        await().atMost(WAIT).until(() -> store.read(b).lines().isEmpty());
        assertThat(store.read(other).lines()).extracting(StoredLine::productId).containsExactly(P1);
    }

    @Test
    void orderPlaced_lineChangedAfterCheckout_isKept() {
        long atCheckout = store.setQuantity(b, P1, 1);
        store.setQuantity(b, P1, 2); // added again after checkout
        store.setQuantity(other, P2, 1);

        send(key, "OrderPlaced", orderPlaced(b, atCheckout, P1));
        awaitHandled(key, other, P2);

        assertThat(store.read(b).lines()).extracting(StoredLine::productId, StoredLine::quantity)
                .containsExactly(tuple(P1, 2));
    }

    @Test
    void orderPlaced_sameMessageAgain_changesNothing() {
        long version = store.setQuantity(b, P1, 1);
        store.setQuantity(other, P2, 1);
        UUID id = send(key, "OrderPlaced", orderPlaced(b, version, P1));
        await().atMost(WAIT).until(() -> store.read(b).lines().isEmpty());

        store.setQuantity(b, P1, 1); // the buyer adds it again
        resend(key, id, "OrderPlaced", orderPlaced(b, version, P1));
        awaitHandled(key, other, P2);

        assertThat(store.read(b).lines()).extracting(StoredLine::productId).containsExactly(P1);
    }

    @Test
    void otherOrderEventTypes_areIgnored() {
        long version = store.setQuantity(b, P1, 1);
        store.setQuantity(other, P2, 1);

        send(key, "OrderReserved", orderPlaced(b, version, P1));
        awaitHandled(key, other, P2);

        assertThat(store.read(b).lines()).extracting(StoredLine::productId).containsExactly(P1);
    }

    @Test
    void orderPlaced_flashSaleOrder_isIgnored() {
        store.setQuantity(b, P1, 1);
        store.setQuantity(other, P2, 1);

        // "Buy now" never went through the cart: no cartVersion, and the cart keeps the same product.
        UUID id = send(key, "OrderPlaced",
                "{\"orderId\":\"o\",\"buyerId\":\"%s\",\"flashSaleId\":\"%s\",\"cartVersion\":null,\"lines\":[{\"productId\":\"%s\",\"quantity\":1}]}"
                        .formatted(b, UUID.randomUUID(), P1));
        awaitHandled(key, other, P2);

        assertThat(store.read(b).lines()).extracting(StoredLine::productId).containsExactly(P1);
        assertThat(isDeadLettered(id, Duration.ofSeconds(3))).isFalse();
    }

    @Test
    void orderPlaced_withoutCartVersion_isDeadLettered() {
        store.setQuantity(b, P1, 1);

        UUID id = send(key, "OrderPlaced", "{\"buyerId\":\"%s\",\"lines\":[{\"productId\":\"%s\"}]}".formatted(b, P1));

        assertThat(deadLetterReason(id)).contains("InvalidMessageException");
        assertThat(store.read(b).lines()).extracting(StoredLine::productId).containsExactly(P1);
    }

    @Test
    void orderPlaced_withoutBuyerIdOrLines_isDeadLettered() {
        UUID noBuyer = send(key, "OrderPlaced", "{\"cartVersion\":1,\"lines\":[{\"productId\":\"%s\"}]}".formatted(P1));
        UUID noLines = send(key, "OrderPlaced", "{\"buyerId\":\"%s\",\"cartVersion\":1}".formatted(b));

        assertThat(deadLetterReason(noBuyer)).contains("InvalidMessageException");
        assertThat(deadLetterReason(noLines)).contains("InvalidMessageException");
    }

    @Test
    void redisDown_isRetriedThenApplied() throws InterruptedException {
        long version = store.setQuantity(b, P1, 1);
        var docker = redisContainer.getDockerClient();
        docker.pauseContainerCmd(redisContainer.getContainerId()).exec();
        UUID id;
        try {
            id = send(key, "OrderPlaced", orderPlaced(b, version, P1));
            Thread.sleep(3000);
        } finally {
            docker.unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }

        await().atMost(WAIT).until(() -> store.read(b).lines().isEmpty());
        assertThat(isDeadLettered(id, Duration.ofSeconds(3))).isFalse();
    }

    /** Sends an OrderPlaced for another buyer with the same key and waits until its line is gone. */
    private void awaitHandled(String key, String marker, UUID productId) {
        long version = store.read(marker).version();
        send(key, "OrderPlaced", orderPlaced(marker, version, productId));
        await().atMost(WAIT).until(() -> store.read(marker).lines().isEmpty());
    }

    private static String orderPlaced(String buyerId, long cartVersion, UUID... productIds) {
        String lines = String.join(",", Arrays.stream(productIds)
                .map(id -> "{\"productId\":\"%s\",\"quantity\":1,\"extra\":true}".formatted(id)).toList());
        return "{\"orderId\":\"o\",\"buyerId\":\"%s\",\"cartVersion\":%d,\"lines\":[%s]}"
                .formatted(buyerId, cartVersion, lines);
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

    /** The exception headers of the dead-lettered copy of the message, joined; fails if none arrives. */
    private String deadLetterReason(UUID messageId) {
        String reason = findDeadLetter(messageId, WAIT);
        if (reason == null) {
            throw new AssertionError("message " + messageId + " never reached order-events-dlt");
        }
        return reason;
    }

    private boolean isDeadLettered(UUID messageId, Duration wait) {
        return findDeadLetter(messageId, wait) != null;
    }

    private String findDeadLetter(UUID messageId, Duration wait) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafkaContainer.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of("order-events-dlt"));
            long deadline = System.nanoTime() + wait.toNanos();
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
        return null;
    }
}
