package com.marketplace.order;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static com.marketplace.order.Shopping.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.TestcontainersConfiguration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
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

@SpringBootTest(properties = RemoteStubs.TOKEN_URI)
@EnableWireMock(@ConfigureWireMock(name = "remote",
        baseUrlProperties = {RemoteStubs.INVENTORY_URL, RemoteStubs.PAYMENT_URL}))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CheckoutTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("remote")
    WireMockServer server;

    Shopping shopping;
    RemoteStubs remote;

    @BeforeEach
    void setUp() {
        shopping = new Shopping(mvc, jdbcTemplate);
        shopping.clean();
        remote = new RemoteStubs(server).happyPath();
    }

    @AfterEach
    void removeInjectedFailures() {
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS inject_failure ON orders");
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_insert");
    }

    @Test
    void checkout_singleShop_paysAndEmptiesCart() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 2);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.checkoutId").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.orders.length()").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.orders[0].orderId").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("PAID");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isNull();
        assertThat(result).bodyJson().extractingPath("$.orders[0].total").isEqualTo(20.00);
        String orderId = read(result, "$.orders[0].orderId");
        server.verify(1, postRequestedFor(urlEqualTo("/internal/reservations/%s/commit".formatted(orderId))));
        assertThat(remote.releaseCalls()).isZero();
        server.verify(postRequestedFor(urlEqualTo("/internal/reservations"))
                .withRequestBody(matchingJsonPath("$.orderId", equalTo(orderId)))
                .withRequestBody(matchingJsonPath("$.lines[0].productId", equalTo(product)))
                .withRequestBody(matchingJsonPath("$.lines[0].quantity", equalTo("2"))));
        assertThat(orderStatusInDatabase(orderId)).isEqualTo("PAID");
        assertCartContains("b1");
    }

    @Test
    void checkout_twoShops_createsOneOrderPerShopWithSameCheckoutId() {
        var shopA = shopping.shop("s1");
        var shopB = shopping.shop("s2");
        shopping.addToCart("b1", shopping.product("s1", shopA, "10.00"), 1);
        shopping.addToCart("b1", shopping.product("s2", shopB, "7.00"), 2);
        shopping.addToCart("b1", shopping.product("s1", shopA, "3.00"), 1);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[*].shopId").asArray().containsExactly(shopA, shopB);
        assertThat(result).bodyJson().extractingPath("$.orders[*].total").asArray().containsExactly(13.0, 14.0);
        String checkoutId = read(result, "$.checkoutId");
        assertThat(jdbcTemplate.queryForList("SELECT DISTINCT checkout_id::text FROM orders", String.class))
                .containsExactly(checkoutId);
        assertThat(shopping.orderCount()).isEqualTo(2);
        assertThat(remote.reserveCalls()).isEqualTo(2);
        assertThat(remote.chargeCalls()).isEqualTo(2);
    }

    @Test
    void checkout_oneShopOutOfStock_otherShopStillPaid() {
        var soldOut = shopping.product("s1", shopping.shop("s1"), "10.00");
        var inStock = shopping.product("s2", shopping.shop("s2"), "10.00");
        remote.outOfStock(soldOut);
        shopping.addToCart("b1", soldOut, 1);
        shopping.addToCart("b1", inStock, 1);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("OUT_OF_STOCK");
        assertThat(result).bodyJson().extractingPath("$.orders[1].status").isEqualTo("PAID");
        assertThat(remote.chargeCalls()).isEqualTo(1);
        assertCartContains("b1", soldOut);
    }

    @Test
    void checkout_paymentDeclined_releasesStockAndCancels() {
        var product = shopping.product("s1", shopping.shop("s1"), "20000.00");
        shopping.addToCart("b1", product, 2);
        remote.chargeDeclined();

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("PAYMENT_DECLINED");
        String orderId = read(result, "$.orders[0].orderId");
        server.verify(1, postRequestedFor(urlEqualTo("/internal/reservations/%s/release".formatted(orderId))));
        assertThat(remote.commitCalls()).isZero();
        assertCartContains("b1", product);
    }

    @Test
    void checkout_reserveContended_cancelsWithContention() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 1);
        remote.reserveContended();

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("CONTENTION");
        assertThat(remote.chargeCalls()).isZero();
        assertCartContains("b1", product);
    }

    @Test
    void checkout_inventoryDown_cancelsWithInventoryUnavailableAndKeepsCart() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 1);
        remote.inventoryDown();

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("INVENTORY_UNAVAILABLE");
        assertThat(remote.chargeCalls()).isZero();
        assertCartContains("b1", product);
    }

    @Test
    void checkout_paymentError_releasesAndCancelsWithPaymentUnavailable() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 1);
        remote.chargeFails();

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("PAYMENT_UNAVAILABLE");
        String orderId = read(result, "$.orders[0].orderId");
        server.verify(1, postRequestedFor(urlEqualTo("/internal/reservations/%s/release".formatted(orderId))));
        assertThat(remote.chargeCalls()).isEqualTo(1);
        assertCartContains("b1", product);
    }

    @Test
    void checkout_sendsServiceTokenAndBuyerIdInBody() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 3);

        var result = shopping.checkout("b1");

        String orderId = read(result, "$.orders[0].orderId");
        var bearer = equalTo("Bearer " + RemoteStubs.TOKEN);
        server.verify(postRequestedFor(urlEqualTo("/internal/reservations")).withHeader("Authorization", bearer));
        server.verify(postRequestedFor(urlEqualTo("/internal/payments")).withHeader("Authorization", bearer)
                .withRequestBody(matchingJsonPath("$.orderId", equalTo(orderId)))
                .withRequestBody(matchingJsonPath("$.buyerId", equalTo("b1")))
                .withRequestBody(matchingJsonPath("$.amount", equalTo("30.0"))));
    }

    @Test
    void checkout_usesPriceAtCheckoutTime() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 1);
        assertThat(mvc.put().uri("/api/products/{id}", product).with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Renamed\",\"price\":12.00}")).hasStatusOk();

        var result = shopping.checkout("b1");

        assertThat(result).bodyJson().extractingPath("$.orders[0].total").isEqualTo(12.00);
        var line = jdbcTemplate.queryForMap("SELECT product_name, unit_price::text AS price FROM order_lines");
        assertThat(line).containsEntry("product_name", "Renamed").containsEntry("price", "12.00");
    }

    @Test
    void checkout_withDeletedProduct_returns422AndCreatesNoOrder() {
        var shop = shopping.shop("s1");
        var kept = shopping.product("s1", shop, "10.00");
        var deleted = shopping.product("s1", shop, "10.00");
        shopping.addToCart("b1", kept, 1);
        shopping.addToCart("b1", deleted, 1);
        assertThat(mvc.delete().uri("/api/products/{id}", deleted).with(seller("s1")))
                .hasStatus(HttpStatus.NO_CONTENT);

        var result = shopping.checkout("b1");

        assertProblem(result, HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains(deleted).doesNotContain(kept);
        assertThat(shopping.orderCount()).isZero();
        assertThat(remote.reserveCalls()).isZero();
    }

    @Test
    void checkout_emptyCart_returns422() {
        var result = shopping.checkout("b1");

        assertProblem(result, HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Cart is empty");
    }

    @Test
    void checkout_asSeller_returns403() {
        assertProblem(mvc.post().uri("/api/checkout").with(seller("s1")).exchange(), HttpStatus.FORBIDDEN);
    }

    @Test
    void checkout_unexpectedFailureForOneShop_doesNotLeavePaidItemsInCart() {
        var paid = shopping.product("s1", shopping.shop("s1"), "10.00");
        var brokenShop = shopping.shop("s2");
        var broken = shopping.product("s2", brokenShop, "10.00");
        shopping.addToCart("b1", paid, 1);
        shopping.addToCart("b1", broken, 1);
        jdbcTemplate.execute("CREATE FUNCTION fail_insert() RETURNS trigger LANGUAGE plpgsql AS "
                + "$$ BEGIN RAISE EXCEPTION 'injected'; END $$");
        jdbcTemplate.execute("CREATE TRIGGER inject_failure BEFORE INSERT ON orders FOR EACH ROW "
                + "WHEN (NEW.shop_id = '%s') EXECUTE FUNCTION fail_insert()".formatted(brokenShop));

        var result = shopping.checkout("b1");

        assertProblem(result, HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(shopping.orderCount()).isEqualTo(1);
        assertCartContains("b1", broken);
    }

    // Catalog still announces new products, but nothing in this application listens any more.
    @Test
    void createProduct_recordsNoEventPublication() {
        shopping.product("s1", shopping.shop("s1"), "10.00");

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM event_publication", Integer.class)).isZero();
    }

    private String orderStatusInDatabase(String orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?::uuid", String.class, orderId);
    }

    private void assertCartContains(String buyerId, String... productIds) {
        var cart = mvc.get().uri("/api/cart").with(buyer(buyerId)).exchange();
        assertThat(Shopping.<List<String>>read(cart, "$.items[*].productId")).containsExactly(productIds);
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
