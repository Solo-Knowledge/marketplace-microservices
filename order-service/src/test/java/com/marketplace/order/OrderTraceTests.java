package com.marketplace.order;

import static com.marketplace.order.TestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.marketplace.common.messaging.MessageHeaderNames;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.search.Search;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** What happens to an order later joins the trace of the checkout that placed it; the saga is counted. */
@SpringBootTest(properties = "marketplace.order.deadline-check-interval=1h")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderTraceTests {

    static final String STORED = "{\"traceparent\":\"00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01\"}";
    static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    static final String OTHER_TRACE_ID = "11111111111111111111111111111111";

    @Autowired MockMvcTester mvc;
    @Autowired KafkaTemplate<String, String> kafkaTemplate;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PaymentDeadlineJob job;
    @Autowired OrderRepository orderRepository;
    @Autowired OrderMetrics metrics;
    @Autowired MeterRegistry meters;
    @Autowired PlatformTransactionManager txManager;

    Orders orders;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
    }

    @Test
    void pay_continuesTheTraceOfTheCheckout() {
        var orderId = reserved("now() + interval '10 minutes'", STORED);

        var result = mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1"))
                .header("traceparent", "00-" + OTHER_TRACE_ID + "-2222222222222222-01").exchange();

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(traceContext("ChargePayment")).contains(TRACE_ID).doesNotContain(OTHER_TRACE_ID);
        assertThat(traceContext("OrderPaymentStarted")).contains(TRACE_ID).doesNotContain(OTHER_TRACE_ID);
    }

    @Test
    void paymentDeadline_continuesTheTraceOfTheCheckout() {
        reserved("now() - interval '1 minute'", STORED);

        assertThat(job.expireOverdue()).isEqualTo(1);

        assertThat(traceContext("ReleaseStock")).contains(TRACE_ID);
        assertThat(traceContext("OrderCancelled")).contains(TRACE_ID);
    }

    @Test
    void orderWithoutTrace_canStillBePaid() {
        var orderId = reserved("now() + interval '10 minutes'", null);

        var result = mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(orders.outbox("ChargePayment")).hasSize(1);
    }

    @Test
    void orderReserved_recordsTheReservationTimer() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);
        long timerBefore = meters.get("marketplace.order.reservation").timer().count();
        double reservedBefore = eventCount("OrderReserved");

        sendStockReserved(orderId);

        await().atMost(30, TimeUnit.SECONDS)
                .until(() -> meters.get("marketplace.order.reservation").timer().count() == timerBefore + 1);
        assertThat(eventCount("OrderReserved")).isEqualTo(reservedBefore + 1);
    }

    @Test
    void rolledBackChange_isNotCounted() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);
        double before = eventCount("OrderRolledBack");

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            metrics.published(orderRepository.findById(orderId).orElseThrow(), "OrderRolledBack");
            status.setRollbackOnly();
        });

        assertThat(eventCount("OrderRolledBack")).isEqualTo(before);
    }

    // --- helpers

    private UUID reserved(String deadlineSql, String traceContext) {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);
        jdbcTemplate.update("UPDATE orders SET payment_deadline = " + deadlineSql + ", trace_context = ? WHERE id = ?",
                traceContext, orderId);
        return orderId;
    }

    private String traceContext(String type) {
        return jdbcTemplate.queryForObject("SELECT tracingspancontext FROM outbox WHERE type = ?", String.class, type);
    }

    private double eventCount(String type) {
        var counter = Search.in(meters).name("marketplace.order.events").tag("type", type).counter();
        return counter == null ? 0 : counter.count();
    }

    private void sendStockReserved(UUID orderId) {
        var record = new ProducerRecord<>("inventory-events", orderId.toString(), "{\"orderId\":\"" + orderId + "\"}");
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_ID,
                UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8)));
        record.headers().add(new RecordHeader(MessageHeaderNames.MESSAGE_TYPE,
                "StockReserved".getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(record).join();
    }
}
