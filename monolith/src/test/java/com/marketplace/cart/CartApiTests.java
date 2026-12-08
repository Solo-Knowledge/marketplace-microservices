package com.marketplace.cart;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.marketplace.TestcontainersConfiguration;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CartApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    String shopId;
    String productId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE products, shops, cart_items");
        shopId = createdId(mvc.post().uri("/api/shops").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Shop\",\"slug\":\"cart-shop\"}").exchange());
        productId = createdId(mvc.post().uri("/api/products").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"shopId\":\"%s\",\"name\":\"Keyboard\",\"price\":19.99}".formatted(shopId))
                .exchange());
    }

    @Test
    void putItem_thenGetCart_showsLineAndTotal() {
        assertThat(putItem("b1", productId, 3)).hasStatusOk()
                .bodyJson().extractingPath("$.total").isEqualTo(59.97);

        var cart = getCart("b1");

        assertThat(cart).bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(cart).bodyJson().extractingPath("$.items[0].productId").isEqualTo(productId);
        assertThat(cart).bodyJson().extractingPath("$.items[0].shopId").isEqualTo(shopId);
        assertThat(cart).bodyJson().extractingPath("$.items[0].name").isEqualTo("Keyboard");
        assertThat(cart).bodyJson().extractingPath("$.items[0].unitPrice").isEqualTo(19.99);
        assertThat(cart).bodyJson().extractingPath("$.items[0].quantity").isEqualTo(3);
        assertThat(cart).bodyJson().extractingPath("$.items[0].lineTotal").isEqualTo(59.97);
        assertThat(cart).bodyJson().extractingPath("$.items[0].available").isEqualTo(true);
        assertThat(cart).bodyJson().extractingPath("$.total").isEqualTo(59.97);
    }

    @Test
    void putItem_twice_setsQuantityNotAdds() {
        putItem("b1", productId, 3);

        assertThat(putItem("b1", productId, 2)).hasStatusOk()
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
                return putItem("b1", productId, 1).getResponse().getStatus();
            }, executor)).toList();
            start.countDown();

            assertThat(requests.stream().map(CompletableFuture::join)).containsOnly(200);
        }
    }

    @Test
    void putItem_unknownProduct_returns404() {
        assertProblem(putItem("b1", UUID.randomUUID().toString(), 1), HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 100})
    void putItem_invalidQuantity_returns400(int quantity) {
        var result = putItem("b1", productId, quantity);

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("quantity");
    }

    @Test
    void deleteItem_removesLine_andIsIdempotent() {
        putItem("b1", productId, 1);

        assertThat(deleteItem("b1")).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(deleteItem("b1")).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(getCart("b1")).bodyJson().extractingPath("$.items.length()").isEqualTo(0);
    }

    @Test
    void cart_isPerBuyer() {
        putItem("b1", productId, 1);

        assertThat(getCart("b2")).bodyJson().extractingPath("$.items.length()").isEqualTo(0);
    }

    @Test
    void getCart_withDeletedProduct_marksLineUnavailable() {
        putItem("b1", productId, 2);
        assertThat(mvc.delete().uri("/api/products/{id}", productId).with(seller("s1")))
                .hasStatus(HttpStatus.NO_CONTENT);

        var cart = getCart("b1");

        assertThat(cart).hasStatusOk();
        assertThat(cart).bodyJson().extractingPath("$.items[0].available").isEqualTo(false);
        assertThat(cart).bodyJson().extractingPath("$.items[0].unitPrice").isNull();
        assertThat(cart).bodyJson().extractingPath("$.items[0].quantity").isEqualTo(2);
        assertThat(cart).bodyJson().extractingPath("$.total").isEqualTo(0);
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

    private static String createdId(MvcTestResult result) {
        assertThat(result).hasStatus(HttpStatus.CREATED);
        var location = result.getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
