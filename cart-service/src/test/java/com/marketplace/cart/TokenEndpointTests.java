package com.marketplace.cart;

import static com.marketplace.cart.TestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.cart.CatalogStubs.Product;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/**
 * Keycloak hangs while the catalog is fine. The service token is cached per context, so each test needs a fresh
 * one, otherwise an earlier test's token would hide the hang. The context is dirtied after each test, not before:
 * the WireMock server is injected into the test instance before a "before" dirtying would replace it, which
 * leaves the stubs on a stopped server. The extra property keeps the context out of the cache other classes
 * share, so the first test does not inherit a token either.
 */
@SpringBootTest(properties = {"test.fresh-token=true", CatalogStubs.TOKEN_URI, TestcontainersConfiguration.NO_REDIS_USER,
        TestcontainersConfiguration.NO_REDIS_PASSWORD})
@EnableWireMock(@ConfigureWireMock(name = "catalog", baseUrlProperties = CatalogStubs.CATALOG_URL))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
class TokenEndpointTests {

    private static final Duration LIMIT = Duration.ofSeconds(4);

    @Autowired
    MockMvcTester mvc;

    @Autowired
    CartStore store;

    @InjectWireMock("catalog")
    WireMockServer server;

    String buyerId;
    UUID shopId = UUID.randomUUID();
    Product keyboard = new Product(UUID.randomUUID(), "Keyboard", "19.99", shopId);
    String productId = keyboard.id().toString();

    @BeforeEach
    void setUp() {
        server.resetAll();
        new CatalogStubs(server).withToken().products(keyboard).tokenEndpointHangs();
        buyerId = "b-" + UUID.randomUUID();
    }

    @Test
    void tokenEndpointHangs_cartStillOpensWithoutDetails() {
        // Seeded through the store: adding through the API would need the token this test is about.
        store.setQuantity(buyerId, keyboard.id(), 3);

        long start = System.nanoTime();
        var cart = mvc.get().uri("/api/cart").with(buyer(buyerId)).exchange();
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(cart).hasStatusOk();
        assertThat(cart).bodyJson().extractingPath("$.detailsUnavailable").isEqualTo(true);
        assertThat(took).isLessThan(LIMIT);
    }

    @Test
    void tokenEndpointHangs_addingAProductAnswers503() {
        long start = System.nanoTime();
        var result = mvc.put().uri("/api/cart/items/{id}", productId).with(buyer(buyerId))
                .contentType(APPLICATION_JSON).content("{\"quantity\":1}").exchange();
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(took).isLessThan(LIMIT);
        assertThat(store.read(buyerId).lines()).isEmpty();
    }
}
