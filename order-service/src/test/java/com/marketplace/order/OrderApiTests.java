package com.marketplace.order;

import static com.marketplace.order.TestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.util.UUID;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(properties = MonolithStubs.TOKEN_URI)
@EnableWireMock(@ConfigureWireMock(name = "monolith", baseUrlProperties = {MonolithStubs.MONOLITH_URL, MonolithStubs.CART_URL}))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("monolith")
    WireMockServer server;

    Orders orders;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
    }

    @Test
    void list_returnsOnlyMyOrdersNewestFirst() {
        var first = orders.insert("b1", shopId, "s1", OrderStatus.PAID).toString();
        orders.insert("b2", shopId, "s1", OrderStatus.PAID);
        var second = orders.insert("b1", shopId, "s1", OrderStatus.PENDING).toString();

        var result = mvc.get().uri("/api/orders").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(second, first);
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.content[0].status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.content[0].shopName").isEqualTo("Shop");
    }

    @Test
    void circuitBreakers_areReadableWithoutToken_otherActuatorEndpointsAreNot() {
        assertThat(mvc.get().uri("/actuator/circuitbreakers").exchange()).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/env").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void get_someoneElsesOrder_returns404() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PAID);

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b2")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Order " + orderId + " not found");
    }

    @Test
    void get_includesShopNameDeadlineAndFailure() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);
        jdbcTemplate.update("""
                UPDATE orders SET payment_deadline = '2026-12-09T08:15:00Z', payment_failure = 'INSUFFICIENT_FUNDS'
                WHERE id = ?""", orderId);

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.shopName").isEqualTo("Shop");
        assertThat(result).bodyJson().extractingPath("$.paymentDeadline").isEqualTo("2026-12-09T08:15:00Z");
        assertThat(result).bodyJson().extractingPath("$.paymentFailure").isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(result).bodyJson().extractingPath("$.lines[0].productName").isEqualTo("Product");
        assertThat(result).bodyJson().extractingPath("$.lines[0].lineTotal").isEqualTo(10.00);
    }
}
