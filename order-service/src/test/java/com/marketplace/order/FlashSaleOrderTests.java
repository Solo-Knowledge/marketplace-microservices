package com.marketplace.order;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.marketplace.order.TestUsers.buyer;
import static com.marketplace.order.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import com.jayway.jsonpath.JsonPath;
import com.marketplace.order.MonolithStubs.Product;
import java.io.UnsupportedEncodingException;
import java.util.List;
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
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/** "Buy now": inventory, the monolith and Keycloak's token endpoint are one WireMock server. */
@SpringBootTest(properties = MonolithStubs.TOKEN_URI)
@EnableWireMock(@ConfigureWireMock(name = "monolith", baseUrlProperties = {
        MonolithStubs.MONOLITH_URL, MonolithStubs.CART_URL, InventoryStubs.INVENTORY_URL}))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FlashSaleOrderTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("monolith")
    WireMockServer server;

    Orders orders;
    MonolithStubs monolith;
    InventoryStubs inventory;
    UUID saleId = UUID.randomUUID();
    UUID shopId = UUID.randomUUID();
    Product product = new Product(UUID.randomUUID(), "Phone", "59.00", shopId, "Shop A", "seller-a");

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
        server.resetAll();
        monolith = new MonolithStubs(server).withToken();
        inventory = new InventoryStubs(server).releases(saleId);
    }

    @Test
    void buyNow_claimed_createsAPendingOrderAtTheSalePrice() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.products(product);

        var result = buyNow("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.flashSaleId").isEqualTo(saleId.toString());
        assertThat(result).bodyJson().extractingPath("$.shopId").isEqualTo(shopId.toString());
        assertThat(result).bodyJson().extractingPath("$.lines.length()").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.lines[0].productId").isEqualTo(product.id().toString());
        assertThat(result).bodyJson().extractingPath("$.lines[0].quantity").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.lines[0].unitPrice").isEqualTo(29.00);
        assertThat(result).bodyJson().extractingPath("$.total").isEqualTo(29.00);
        server.verify(1, postRequestedFor(urlPathEqualTo("/internal/flash-sales/" + saleId + "/claims"))
                .withHeader("Authorization", equalTo("Bearer " + MonolithStubs.TOKEN))
                .withRequestBody(matchingJsonPath("$.buyerId", equalTo("b1"))));

        String orderId = id(result);
        assertThat(jdbcTemplate.queryForObject("SELECT flash_sale_id FROM orders", UUID.class)).isEqualTo(saleId);
        assertThat(jdbcTemplate.queryForObject("SELECT cart_version FROM orders", Long.class)).isNull();
        assertThat(orders.outbox("ReserveStock")).singleElement().satisfies(row -> {
            assertThat(row.key()).isEqualTo(orderId);
            assertThat(row.<String>read("$.orderId")).isEqualTo(orderId);
            assertThat(row.<List<Object>>read("$.lines")).hasSize(1);
            assertThat(row.<String>read("$.lines[0].productId")).isEqualTo(product.id().toString());
            assertThat(row.<Integer>read("$.lines[0].quantity")).isEqualTo(1);
            assertThat(row.<String>read("$.flashSaleId")).isEqualTo(saleId.toString());
            assertThat(row.<String>read("$.buyerId")).isEqualTo("b1");
        });
        assertThat(orders.outbox("OrderPlaced")).singleElement().satisfies(row -> {
            assertThat(row.<String>read("$.flashSaleId")).isEqualTo(saleId.toString());
            assertThat(row.<Object>read("$.cartVersion")).isNull();
            assertThat(row.<String>read("$.status")).isEqualTo("PENDING");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOLD_OUT", "SALE_NOT_OPEN", "ALREADY_USED"})
    void buyNow_refused_is409WithTheSameCode_andNoOrder(String code) {
        inventory.refused(saleId, code);
        monolith.products(product);

        var result = buyNow("b1");

        assertProblem(result, HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
        assertThat(inventory.claimRequests(saleId)).isEqualTo(1);
        assertThat(inventory.releaseRequests(saleId, "b1")).isZero();
    }

    @Test
    void buyNow_again_returnsTheSameOrder() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.products(product);

        var first = buyNow("b1");
        var second = buyNow("b1");

        assertThat(first).hasStatusOk();
        assertThat(second).hasStatusOk();
        assertThat(id(second)).isEqualTo(id(first));
        assertThat(orders.count()).isEqualTo(1);
        assertThat(orders.outbox("OrderPlaced")).hasSize(1);
        assertThat(orders.outbox("ReserveStock")).hasSize(1);
    }

    @Test
    void buyNow_twiceAtOnce_createsOneOrder() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.products(product);

        var start = new CountDownLatch(1);
        List<MvcTestResult> results;
        try (var executor = Executors.newFixedThreadPool(5)) {
            var running = IntStream.range(0, 5).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return buyNow("b1");
            }, executor)).toList();
            start.countDown();
            results = running.stream().map(CompletableFuture::join).toList();
        }

        assertThat(results).allSatisfy(r -> assertThat(r).hasStatusOk());
        assertThat(results.stream().map(this::id).distinct()).hasSize(1);
        assertThat(orders.count()).isEqualTo(1);
        assertThat(orders.outbox("OrderPlaced")).hasSize(1);
    }

    @Test
    void buyNow_inventoryFailsOnce_isRetried() {
        inventory.failsOnceThenClaimed(saleId, product.id(), "29.00");
        monolith.products(product);

        var result = buyNow("b1");

        assertThat(result).hasStatusOk();
        assertThat(inventory.claimRequests(saleId)).isEqualTo(2);
        assertThat(orders.count()).isEqualTo(1);
        assertThat(inventory.releaseRequests(saleId, "b1")).isZero();
    }

    @Test
    void buyNow_inventoryDown_is503_andNoOrder() {
        inventory.down(saleId);
        monolith.products(product);

        var result = buyNow("b1");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("The flash sale could not be reached, try again");
        // One call and two retries (spec 7.2).
        assertThat(inventory.claimRequests(saleId)).isEqualTo(3);
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void buyNow_inventoryAnswers500_is503_andNoOrder() {
        inventory.fails(saleId);
        monolith.products(product);

        var result = buyNow("b1");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(orders.count()).isZero();
        // Inventory may have claimed before it failed: the slot is given back.
        assertThat(inventory.releaseRequests(saleId, "b1")).isEqualTo(1);
    }

    @Test
    void buyNow_catalogDown_is503_andNoOrder() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.productsFail(Fault.CONNECTION_RESET_BY_PEER);

        var result = buyNow("b1");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("The product details could not be read, try again");
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
        assertThat(inventory.releaseRequests(saleId, "b1")).isEqualTo(1);
    }

    @Test
    void buyNow_catalogDown_releaseFails_isStill503() {
        inventory.claimed(saleId, product.id(), "29.00").releaseFails(saleId);
        monolith.productsFail(Fault.CONNECTION_RESET_BY_PEER);

        var result = buyNow("b1");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("The product details could not be read, try again");
        assertThat(inventory.releaseRequests(saleId, "b1")).isPositive();
    }

    @Test
    void buyNow_catalogDown_withAnOrderAlready_keepsTheClaim() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.products(product);
        assertThat(buyNow("b1")).hasStatusOk();
        monolith.productsFail(Fault.CONNECTION_RESET_BY_PEER);

        var again = buyNow("b1");

        assertProblem(again, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(orders.count()).isEqualTo(1);
        assertThat(inventory.releaseRequests(saleId, "b1")).isZero();
    }

    @Test
    void buyNow_productGoneFromCatalog_is422_andNoOrder() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.products();

        var result = buyNow("b1");

        assertProblem(result, HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
        assertThat(inventory.releaseRequests(saleId, "b1")).isEqualTo(1);
    }

    @Test
    void buyNow_unknownSale_is404() {
        inventory.unknown(saleId);

        var result = buyNow("b1");

        assertProblem(result, HttpStatus.NOT_FOUND);
        assertThat(orders.count()).isZero();
        assertThat(inventory.releaseRequests(saleId, "b1")).isZero();
    }

    @Test
    void buyNow_asSeller_is403() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.products(product);

        var result = mvc.post().uri("/api/flash-sales/{id}/orders", saleId).with(seller("s1")).exchange();

        assertProblem(result, HttpStatus.FORBIDDEN);
        assertThat(inventory.claimRequests(saleId)).isZero();
        assertThat(orders.count()).isZero();
    }

    @Test
    void flashSaleOrder_showsItsSaleInTheBuyersList() {
        inventory.claimed(saleId, product.id(), "29.00");
        monolith.products(product);
        assertThat(buyNow("b1")).hasStatusOk();

        var list = mvc.get().uri("/api/orders").with(buyer("b1")).exchange();

        assertThat(list).hasStatusOk();
        assertThat(list).bodyJson().extractingPath("$.content[0].flashSaleId").isEqualTo(saleId.toString());
    }

    private MvcTestResult buyNow(String buyerId) {
        return mvc.post().uri("/api/flash-sales/{id}/orders", saleId).with(buyer(buyerId)).exchange();
    }

    private String id(MvcTestResult result) {
        try {
            return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
