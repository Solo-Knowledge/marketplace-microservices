package com.marketplace.notification;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.common.messaging.MessageHeaderNames;
import com.marketplace.notification.Mailpit.Mail;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(properties = {
        KeycloakStubs.TOKEN_URI,
        "marketplace.kafka.retry-interval=100ms",
        "marketplace.kafka.transient-initial=100ms"
})
@EnableWireMock(@ConfigureWireMock(name = "keycloak", baseUrlProperties = KeycloakStubs.KEYCLOAK_URL))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class NotificationTests {

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    @Qualifier("mailpit")
    GenericContainer<?> mailpitContainer;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    MockMvcTester mvc;

    @MockitoSpyBean
    JavaMailSender mailSender;

    @InjectWireMock("keycloak")
    WireMockServer server;

    Mailpit mailpit;
    KeycloakStubs keycloak;
    final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mailpit = new Mailpit(mailpitContainer);
        mailpit.clear();
        server.resetAll();
        keycloak = new KeycloakStubs(server).withToken().user("b1", "b1@example.test").user("s1", "s1@example.test");
    }

    @Test
    void orderPaid_emailsBuyerAndSeller() {
        send(UUID.randomUUID(), "OrderPaid", order(orderId, "Nhà Trà", "b1"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(orderId) == 2);

        List<Mail> mails = mailpit.forOrder(orderId);
        String shortId = orderId.toString().substring(0, 8);
        assertThat(mails).containsExactlyInAnyOrder(
                new Mail("b1@example.test", "Đơn " + shortId + " đã được thanh toán"),
                new Mail("s1@example.test", "Shop Nhà Trà có đơn mới đã thanh toán"));
    }

    @Test
    void duplicateMessage_sendsOnce() {
        var id = UUID.randomUUID();
        var marker = UUID.randomUUID();
        send(id, "OrderShipped", order(orderId, "Shop", "b1"));
        send(id, "OrderShipped", order(orderId, "Shop", "b1"));
        send(UUID.randomUUID(), "OrderShipped", order(marker, "Shop", "b1"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(marker) == 1);

        assertThat(mailpit.count(orderId)).isEqualTo(1);
    }

    @Test
    void smtpDown_isRetried_thenSentOnce() {
        var failures = new AtomicInteger();
        doAnswer(invocation -> {
            if (failures.getAndIncrement() < 2) {
                throw new MailSendException("smtp down");
            }
            return invocation.callRealMethod();
        }).when(mailSender).send(any(MimeMessage.class));

        send(UUID.randomUUID(), "OrderShipped", order(orderId, "Shop", "b1"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(orderId) == 1);
        assertThat(failures.get()).isGreaterThanOrEqualTo(3);
        assertThat(deadLetters(orderId)).isEmpty();
    }

    @Test
    void keycloakDown_isRetried_thenSent() {
        keycloak.userAfterFailure("b9", "b9@example.test", 503);

        send(UUID.randomUUID(), "OrderShipped", order(orderId, "Shop", "b9"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(orderId) == 1);
        assertThat(mailpit.forOrder(orderId).get(0).to()).isEqualTo("b9@example.test");
        assertThat(deadLetters(orderId)).isEmpty();
    }

    @Test
    void sellerLookupFailing_isRetried_andBuyerIsEmailedOnce() {
        keycloak.userAfterFailure("s1", "s1@example.test", 503);

        send(UUID.randomUUID(), "OrderPaid", order(orderId, "Shop", "b1"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(orderId) == 2);
        assertThat(mailpit.forOrder(orderId)).extracting(Mail::to)
                .containsExactlyInAnyOrder("b1@example.test", "s1@example.test");
        verify(mailSender, times(2)).send(any(MimeMessage.class));
    }

    @Test
    void recipientUnknownOrWithoutEmail_isSkipped() {
        keycloak.unknownUser("gone").userWithoutEmail("noemail");
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var other = UUID.randomUUID();
        send(first, "OrderShipped", order(orderId, "Shop", "gone"));
        send(second, "OrderShipped", order(other, "Shop", "noemail"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> processed(first) == 1 && processed(second) == 1);

        assertThat(mailpit.count(orderId)).isZero();
        assertThat(mailpit.count(other)).isZero();
        assertThat(deadLetters(orderId)).isEmpty();
        assertThat(deadLetters(other)).isEmpty();
    }

    @Test
    void emailLookups_areCached() {
        var marker = UUID.randomUUID();
        keycloak.user("b-cached", "cached@example.test");
        send(UUID.randomUUID(), "OrderShipped", order(orderId, "Shop", "b-cached"));
        send(UUID.randomUUID(), "OrderDelivered", order(marker, "Shop", "b-cached"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(orderId) == 1 && mailpit.count(marker) == 1);

        server.verify(1, getRequestedFor(com.github.tomakehurst.wiremock.client.WireMock
                .urlPathEqualTo(KeycloakStubs.userPath("b-cached"))));
    }

    @Test
    void vietnameseSubjectAndShopName_arriveIntact() {
        send(UUID.randomUUID(), "OrderPaid", order(orderId, "Nhà Trà Đặc Sản", "b1"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(orderId) == 2);

        assertThat(mailpit.forOrder(orderId)).extracting(Mail::subject)
                .contains("Shop Nhà Trà Đặc Sản có đơn mới đã thanh toán");
    }

    @Test
    void ignoredTypes_sendNothing() {
        var marker = UUID.randomUUID();
        send(UUID.randomUUID(), "OrderPlaced", order(orderId, "Shop", "b1"));
        send(UUID.randomUUID(), "OrderSellerConfirmed", order(orderId, "Shop", "b1"));
        send(UUID.randomUUID(), "OrderShipped", order(marker, "Shop", "b1"));

        await().atMost(60, TimeUnit.SECONDS).until(() -> mailpit.count(marker) == 1);

        assertThat(mailpit.count(orderId)).isZero();
    }

    @Test
    void malformedOrderEvent_goesToDlt() {
        send(UUID.randomUUID(), "OrderPaid", "{\"orderId\":null,\"buyerId\":\"b1\"}", orderId);
        var noBuyer = UUID.randomUUID();
        send(UUID.randomUUID(), "OrderPaid", "{\"orderId\":\"" + noBuyer + "\"}", noBuyer);

        await().atMost(60, TimeUnit.SECONDS).until(() -> !deadLetters(orderId).isEmpty() && !deadLetters(noBuyer).isEmpty());

        assertThat(mailpit.count(noBuyer)).isZero();
    }

    @Test
    void health_isOpen_andNothingElseIs() {
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/info")).hasStatus(403);
        assertThat(mvc.get().uri("/emails")).hasStatus(403);
    }

    // --- helpers

    /** A full order snapshot as order-service publishes it; unknown fields must be ignored. */
    private static String order(UUID id, String shopName, String buyerId) {
        return """
                {"orderId":"%s","checkoutId":"%s","buyerId":"%s","shopId":"%s","shopName":"%s","sellerId":"s1",
                 "status":"PAID","total":1234.50,"paymentDeadline":"2026-12-11T08:15:00Z","trackingCode":"MP3F9A0C21BE",
                 "unknownFutureField":{"a":1},
                 "lines":[{"productId":"%s","productName":"Trà sen","quantity":2}]}"""
                .formatted(id, UUID.randomUUID(), buyerId, UUID.randomUUID(), shopName, UUID.randomUUID());
    }

    private void send(UUID messageId, String type, String payload) {
        String key = payload.contains("\"orderId\":null") ? orderId.toString()
                : payload.replaceAll("(?s).*\"orderId\":\"([^\"]+)\".*", "$1");
        send(messageId, type, payload, UUID.fromString(key));
    }

    private void send(UUID messageId, String type, String payload, UUID key) {
        var record = new ProducerRecord<>("order-events", key.toString(), payload);
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                messageId.toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE, type.getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(record).join();
    }

    private Integer processed(UUID messageId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM processed_messages WHERE message_id = ?",
                Integer.class, messageId);
    }

    private List<ConsumerRecord<String, String>> deadLetters(UUID order) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("bootstrap.servers", kafka.getBootstrapServers());
        props.put("group.id", "test-" + UUID.randomUUID());
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of("order-events-dlt"));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            while (System.nanoTime() < deadline) {
                KafkaTestUtils.getRecords(consumer, Duration.ofMillis(500)).forEach(record -> {
                    if (order.toString().equals(record.key())) {
                        found.add(record);
                    }
                });
            }
            return found;
        }
    }
}
