package com.marketplace.order;

import static com.marketplace.order.TestUsers.buyer;
import static com.marketplace.order.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;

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

@SpringBootTest(properties = CatalogStubs.TOKEN_URI)
@EnableWireMock(@ConfigureWireMock(name = "catalog", baseUrlProperties = {CatalogStubs.CATALOG_URL, CatalogStubs.CART_URL}))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("catalog")
    WireMockServer server;

    Orders orders;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
    }

    @Test
    void circuitBreakers_areReadableWithoutToken_otherActuatorEndpointsAreNot() {
        assertThat(mvc.get().uri("/actuator/circuitbreakers").exchange()).hasStatusOk();
        assertThat(mvc.get().uri("/actuator/env").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void orderReads_areNotServedHere() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PAID);

        assertThat(mvc.get().uri("/api/orders").with(buyer("b1"))).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1"))).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/seller/shops/{id}/orders", shopId).with(seller("s1")))
                .hasStatus(HttpStatus.FORBIDDEN);
    }
}
