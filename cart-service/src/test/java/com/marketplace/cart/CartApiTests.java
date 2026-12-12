package com.marketplace.cart;

import static com.marketplace.cart.TestUsers.buyer;
import static com.marketplace.cart.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.cart.CatalogStubs.Product;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(properties = {CatalogStubs.TOKEN_URI, TestcontainersConfiguration.NO_REDIS_USER,
        TestcontainersConfiguration.NO_REDIS_PASSWORD})
@EnableWireMock(@ConfigureWireMock(name = "catalog", baseUrlProperties = CatalogStubs.CATALOG_URL))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CartApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    CartStore store;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redis;

    @InjectWireMock("catalog")
    WireMockServer server;

    CatalogStubs catalog;
    String buyerId;
    UUID shopId = UUID.randomUUID();
    Product keyboard = new Product(UUID.randomUUID(), "Keyboard", "19.99", shopId);
    String productId = keyboard.id().toString();

    @BeforeEach
    void setUp() {
        server.resetAll();
        catalog = new CatalogStubs(server).withToken();
        catalog.products(keyboard);
        buyerId = "b-" + UUID.randomUUID();
    }

    @Test
    void putItem_thenGetCart_showsLineAndTotal() {
        assertThat(putItem(buyerId, productId, 3)).hasStatusOk()
                .bodyJson().extractingPath("$.total").isEqualTo(59.97);

        var cart = getCart(buyerId);

        assertThat(cart).bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(cart).bodyJson().extractingPath("$.items[0].productId").isEqualTo(productId);
        assertThat(cart).bodyJson().extractingPath("$.items[0].shopId").isEqualTo(shopId.toString());
        assertThat(cart).bodyJson().extractingPath("$.items[0].name").isEqualTo("Keyboard");
        assertThat(cart).bodyJson().extractingPath("$.items[0].unitPrice").isEqualTo(19.99);
        assertThat(cart).bodyJson().extractingPath("$.items[0].quantity").isEqualTo(3);
        assertThat(cart).bodyJson().extractingPath("$.items[0].lineTotal").isEqualTo(59.97);
        assertThat(cart).bodyJson().extractingPath("$.items[0].available").isEqualTo(true);
        assertThat(cart).bodyJson().extractingPath("$.total").isEqualTo(59.97);
        assertThat(cart).bodyJson().extractingPath("$.detailsUnavailable").isEqualTo(false);
    }

    @Test
    void get_returnsTheVersion() {
        var put = putItem(buyerId, productId, 1);

        assertThat(put).hasStatusOk();
        long version = store.read(buyerId).version();
        assertThat(version).isPositive();
        assertThat(put).bodyJson().extractingPath("$.version").isEqualTo(version);
        assertThat(getCart(buyerId)).bodyJson().extractingPath("$.version").isEqualTo(version);
    }

    @Test
    void putItem_twice_setsQuantityNotAdds() {
        putItem(buyerId, productId, 3);

        assertThat(putItem(buyerId, productId, 2)).hasStatusOk()
                .bodyJson().extractingPath("$.items[0].quantity").isEqualTo(2);
    }

    @Test
    void putItem_sameNewItemConcurrently_neverFails() {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            var requests = IntStream.range(0, 8).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return putItem(buyerId, productId, 1).getResponse().getStatus();
            }, executor)).toList();
            start.countDown();

            assertThat(requests.stream().map(CompletableFuture::join)).containsOnly(200);
        }
    }

    @Test
    void add_unknownProduct_is404() {
        catalog.products();

        assertProblem(putItem(buyerId, UUID.randomUUID().toString(), 1), HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 100})
    void putItem_invalidQuantity_returns400(int quantity) {
        var result = putItem(buyerId, productId, quantity);

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("quantity");
    }

    @Test
    void deleteItem_removesLine_andIsIdempotent() {
        putItem(buyerId, productId, 1);

        assertThat(deleteItem(buyerId)).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(deleteItem(buyerId)).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(getCart(buyerId)).bodyJson().extractingPath("$.items.length()").isEqualTo(0);
    }

    @Test
    void cart_isPerBuyer() {
        putItem(buyerId, productId, 1);

        assertThat(getCart("other-" + buyerId)).bodyJson().extractingPath("$.items.length()").isEqualTo(0);
    }

    @Test
    void getCart_withDeletedProduct_marksLineUnavailable() {
        putItem(buyerId, productId, 2);
        catalog.products();

        var cart = getCart(buyerId);

        assertThat(cart).hasStatusOk();
        assertThat(cart).bodyJson().extractingPath("$.items[0].available").isEqualTo(false);
        assertThat(cart).bodyJson().extractingPath("$.items[0].unitPrice").isNull();
        assertThat(cart).bodyJson().extractingPath("$.items[0].quantity").isEqualTo(2);
        assertThat(cart).bodyJson().extractingPath("$.total").isEqualTo(0);
    }

    @Test
    void view_catalogBodyCutShort_listsLinesWithoutDetails() {
        putItem(buyerId, productId, 3);
        catalog.catalogBodyCutShort();

        var cart = getCart(buyerId);

        assertThat(cart).hasStatusOk();
        assertThat(cart).bodyJson().extractingPath("$.detailsUnavailable").isEqualTo(true);
    }

    @Test
    void view_catalogDown_listsLinesWithoutDetails() {
        putItem(buyerId, productId, 3);
        catalog.catalogDown();

        var cart = getCart(buyerId);

        assertThat(cart).hasStatusOk();
        assertThat(cart).bodyJson().extractingPath("$.detailsUnavailable").isEqualTo(true);
        assertThat(cart).bodyJson().extractingPath("$.items[0].productId").isEqualTo(productId);
        assertThat(cart).bodyJson().extractingPath("$.items[0].quantity").isEqualTo(3);
        assertThat(cart).bodyJson().extractingPath("$.items[0].available").isEqualTo(true);
        assertThat(cart).bodyJson().extractingPath("$.items[0].name").isNull();
        assertThat(cart).bodyJson().extractingPath("$.items[0].unitPrice").isNull();
        assertThat(cart).bodyJson().extractingPath("$.items[0].lineTotal").isNull();
        assertThat(cart).bodyJson().extractingPath("$.total").isNull();
    }

    @Test
    void add_catalogDown_is503() {
        long before = store.read(buyerId).version();
        catalog.catalogDown();

        assertProblem(putItem(buyerId, productId, 1), HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(store.read(buyerId).version()).isEqualTo(before);
        assertThat(store.read(buyerId).lines()).isEmpty();
    }

    @Test
    void redisDown_is503() {
        var docker = redis.getDockerClient();
        docker.pauseContainerCmd(redis.getContainerId()).exec();
        try {
            var result = getCart(buyerId);

            assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("The cart is unavailable, try again");
        } finally {
            docker.unpauseContainerCmd(redis.getContainerId()).exec();
        }
    }

    @Test
    void cart_asSeller_returns403() {
        assertProblem(mvc.get().uri("/api/cart").with(seller("s1")).exchange(), HttpStatus.FORBIDDEN);
    }

    private MvcTestResult putItem(String buyerId, String product, int quantity) {
        return mvc.put().uri("/api/cart/items/{id}", product).with(buyer(buyerId)).contentType(APPLICATION_JSON)
                .content("{\"quantity\":%d}".formatted(quantity)).exchange();
    }

    private MvcTestResult deleteItem(String buyerId) {
        return mvc.delete().uri("/api/cart/items/{id}", productId).with(buyer(buyerId)).exchange();
    }

    private MvcTestResult getCart(String buyerId) {
        return mvc.get().uri("/api/cart").with(buyer(buyerId)).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
