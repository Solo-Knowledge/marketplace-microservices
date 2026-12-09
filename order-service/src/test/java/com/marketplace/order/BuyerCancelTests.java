package com.marketplace.order;

import static com.marketplace.order.TestUsers.buyer;
import static com.marketplace.order.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class BuyerCancelTests {

    @Autowired
    MockMvcTester mvc;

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
    void cancel_reserved_cancelsAsBuyerCancelled_andWritesReleaseStock() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);

        var result = mvc.post().uri("/api/orders/{id}/cancel", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.cancelReason").isEqualTo("BUYER_CANCELLED");
        assertThat(jdbcTemplate.queryForMap("SELECT status, cancel_reason FROM orders WHERE id = ?", orderId))
                .containsEntry("status", "CANCELLED").containsEntry("cancel_reason", "BUYER_CANCELLED");
        var release = orders.outbox("ReleaseStock");
        assertThat(release).hasSize(1);
        assertThat(release.get(0).topic()).isEqualTo("inventory-commands");
        assertThat(release.get(0).<String>read("$.orderId")).isEqualTo(orderId.toString());
        var cancelled = orders.outbox("OrderCancelled");
        assertThat(cancelled).hasSize(1);
        assertThat(cancelled.get(0).<String>read("$.cancelReason")).isEqualTo("BUYER_CANCELLED");
    }

    @Test
    void cancel_twice_secondReturns200AndWritesNothingMore() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);
        mvc.post().uri("/api/orders/{id}/cancel", orderId).with(buyer("b1")).exchange();
        var outboxBefore = orders.outbox().size();

        var second = mvc.post().uri("/api/orders/{id}/cancel", orderId).with(buyer("b1")).exchange();

        assertThat(second).hasStatusOk();
        assertThat(second).bodyJson().extractingPath("$.cancelReason").isEqualTo("BUYER_CANCELLED");
        assertThat(orders.outbox()).hasSize(outboxBefore).hasSize(2);
    }

    @Test
    void cancel_pending_returns409() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PENDING);

        var result = mvc.post().uri("/api/orders/{id}/cancel", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.CONFLICT).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId))
                .isEqualTo("PENDING");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void cancel_orderCancelledForAnotherReason_returns409() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.CANCELLED);
        jdbcTemplate.update("UPDATE orders SET cancel_reason = 'PAYMENT_EXPIRED' WHERE id = ?", orderId);

        var result = mvc.post().uri("/api/orders/{id}/cancel", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void cancel_someoneElsesOrder_returns404() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);

        var result = mvc.post().uri("/api/orders/{id}/cancel", orderId).with(buyer("b2")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void cancel_unknownOrder_returns404() {
        var result = mvc.post().uri("/api/orders/{id}/cancel", UUID.randomUUID()).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void cancel_asSeller_returns403() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);

        var result = mvc.post().uri("/api/orders/{id}/cancel", orderId).with(seller("s1")).exchange();

        assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void cancel_withoutToken_returns401() {
        var result = mvc.post().uri("/api/orders/{id}/cancel", UUID.randomUUID()).exchange();

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
    }
}
