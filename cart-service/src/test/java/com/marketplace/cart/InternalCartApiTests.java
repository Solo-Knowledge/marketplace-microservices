package com.marketplace.cart;

import static com.marketplace.cart.TestUsers.buyer;
import static com.marketplace.cart.TestUsers.seller;
import static com.marketplace.cart.TestUsers.service;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.cart.CatalogStubs.Product;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(properties = {CatalogStubs.TOKEN_URI, TestcontainersConfiguration.NO_REDIS_USER,
        TestcontainersConfiguration.NO_REDIS_PASSWORD})
@EnableWireMock(@ConfigureWireMock(name = "catalog", baseUrlProperties = CatalogStubs.CATALOG_URL))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InternalCartApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    CartStore store;

    @InjectWireMock("catalog")
    WireMockServer server;

    String buyerId;
    UUID shopId = UUID.randomUUID();
    Product first = new Product(UUID.randomUUID(), "First", "2.50", shopId);
    Product second = new Product(UUID.randomUUID(), "Second", "2.50", shopId);

    @BeforeEach
    void setUp() {
        server.resetAll();
        new CatalogStubs(server).withToken().products(first, second);
        buyerId = "b-" + UUID.randomUUID();
    }

    @Test
    void internalCart_returnsVersionAndLinesInOrderAdded() throws InterruptedException {
        putItem(buyerId, second.id(), 1);
        Thread.sleep(5); // the order of the lines is the order they were added, to the millisecond
        putItem(buyerId, first.id(), 4);

        var result = cart(service(), buyerId);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.version").isEqualTo(store.read(buyerId).version());
        assertThat(result).bodyJson().extractingPath("$.lines.length()").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.lines[0].productId").isEqualTo(second.id().toString());
        assertThat(result).bodyJson().extractingPath("$.lines[0].quantity").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.lines[1].productId").isEqualTo(first.id().toString());
        assertThat(result).bodyJson().extractingPath("$.lines[1].quantity").isEqualTo(4);
    }

    @Test
    void emptyCart_returnsVersionZeroAndNoLines() {
        var result = cart(service(), "nobody-" + buyerId);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.version").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.lines.length()").isEqualTo(0);
    }

    @Test
    void internalCart_rejectsUserTokens() {
        assertThat(cart(buyer("b1"), "b1")).hasStatus(HttpStatus.FORBIDDEN)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(cart(seller("s1"), "b1")).hasStatus(HttpStatus.FORBIDDEN)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    private MvcTestResult cart(org.springframework.test.web.servlet.request.RequestPostProcessor caller,
            String buyerId) {
        return mvc.get().uri("/internal/carts/{buyerId}", buyerId).with(caller).exchange();
    }

    private void putItem(String buyerId, UUID productId, int quantity) {
        assertThat(mvc.put().uri("/api/cart/items/{id}", productId).with(buyer(buyerId))
                .contentType(APPLICATION_JSON).content("{\"quantity\":" + quantity + "}").exchange()).hasStatusOk();
    }
}
