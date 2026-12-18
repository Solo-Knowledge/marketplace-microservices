package com.marketplace.order;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.marketplace.order.TestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.github.tomakehurst.wiremock.http.Fault;
import com.jayway.jsonpath.JsonPath;
import com.marketplace.order.CatalogStubs.CartItem;
import com.marketplace.order.CatalogStubs.Product;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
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
class CheckoutTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    BulkheadRegistry bulkheads;

    @InjectWireMock("catalog")
    WireMockServer server;

    Orders orders;
    CatalogStubs catalog;
    UUID shopA = UUID.randomUUID();
    UUID shopB = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
        server.resetAll();
        catalog = new CatalogStubs(server).withToken();
    }

    @Test
    void checkout_twoShops_createsPendingOrdersWithSameCheckoutId_andSnapshotsShopSellerNamesAndPrices() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        var p2 = product("Pen", "5.50", shopA, "Shop A", "seller-a");
        var p3 = product("Book", "7.25", shopB, "Shop B", "seller-b");
        catalog.cart("b1", 1, new CartItem(p1.id(), 2), new CartItem(p3.id(), 1), new CartItem(p2.id(), 1))
                .products(p1, p2, p3);

        var result = checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders.length()").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.orders[0].shopId").isEqualTo(shopA.toString());
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isNull();
        assertThat(result).bodyJson().extractingPath("$.orders[0].total").isEqualTo(25.50);
        assertThat(result).bodyJson().extractingPath("$.orders[1].total").isEqualTo(7.25);

        var rows = jdbcTemplate.queryForList("""
                SELECT checkout_id, buyer_id, shop_id, shop_name, seller_id, status, total FROM orders
                ORDER BY shop_name""");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("checkout_id")).isEqualTo(rows.get(1).get("checkout_id"));
        assertThat(rows.get(0)).containsEntry("buyer_id", "b1").containsEntry("shop_name", "Shop A")
                .containsEntry("seller_id", "seller-a").containsEntry("status", "PENDING");
        assertThat(rows.get(1)).containsEntry("shop_name", "Shop B").containsEntry("seller_id", "seller-b");
        var lines = jdbcTemplate.queryForList(
                "SELECT product_name, unit_price, quantity FROM order_lines ORDER BY product_name");
        assertThat(lines).extracting(line -> line.get("product_name")).containsExactly("Book", "Mug", "Pen");
        assertThat(lines.get(1).get("unit_price")).hasToString("10.00");
        assertThat(lines.get(1).get("quantity")).isEqualTo(2);
    }

    @Test
    void checkout_writesReserveStockAndOrderPlacedPerOrder() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        var p3 = product("Book", "7.25", shopB, "Shop B", "seller-b");
        catalog.cart("b1", 1, new CartItem(p1.id(), 2), new CartItem(p3.id(), 1)).products(p1, p3);

        var result = checkout("b1");

        assertThat(result).hasStatusOk();
        String firstOrder = jdbcTemplate.queryForObject("SELECT id::text FROM orders WHERE shop_name = 'Shop A'",
                String.class);
        assertThat(orders.outbox()).hasSize(4);
        var reserves = orders.outbox("ReserveStock");
        var placed = orders.outbox("OrderPlaced");
        assertThat(reserves).hasSize(2).allSatisfy(row -> {
            assertThat(row.topic()).isEqualTo("inventory-commands");
            assertThat(row.key()).isEqualTo(row.<String>read("$.orderId"));
        });
        assertThat(placed).hasSize(2).allSatisfy(row -> {
            assertThat(row.topic()).isEqualTo("order-events");
            assertThat(row.key()).isEqualTo(row.<String>read("$.orderId"));
            assertThat(row.<String>read("$.buyerId")).isEqualTo("b1");
            assertThat(row.<String>read("$.status")).isEqualTo("PENDING");
            // Instants are ISO-8601 strings, not epoch numbers.
            assertThat(row.<String>read("$.createdAt")).matches("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z");
            assertThat(row.<String>read("$.updatedAt")).matches("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z");
        });
        var reserveOfA = reserves.stream().filter(row -> row.key().equals(firstOrder)).findFirst().orElseThrow();
        assertThat(reserveOfA.<List<Object>>read("$.lines")).hasSize(1);
        assertThat(reserveOfA.<String>read("$.lines[0].productId")).isEqualTo(p1.id().toString());
        assertThat(reserveOfA.<Integer>read("$.lines[0].quantity")).isEqualTo(2);
        var placedOfA = placed.stream().filter(row -> row.key().equals(firstOrder)).findFirst().orElseThrow();
        assertThat(placedOfA.<String>read("$.shopName")).isEqualTo("Shop A");
        assertThat(placedOfA.<String>read("$.lines[0].productName")).isEqualTo("Mug");
        assertThat(placedOfA.<Integer>read("$.lines[0].quantity")).isEqualTo(2);
    }

    // An instance missing from application.yml silently gets the default of 20, too few for K3.
    @Test
    void catalogCalls_keepTheirOwnBulkhead() {
        assertThat(bulkheads.bulkhead("catalog").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(100);
    }

    @Test
    void checkout_emptyCart_returns422() {
        catalog.cart("b1", 1);

        var result = checkout("b1");

        assertProblem(result, HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Cart is empty");
        assertThat(orders.count()).isZero();
    }

    @Test
    void checkout_productMissingFromCatalog_returns422AndCreatesNothing() {
        var there = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        var gone = product("Gone", "1.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 1, new CartItem(there.id(), 1), new CartItem(gone.id(), 1)).products(there);

        var result = checkout("b1");

        assertProblem(result, HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains(gone.id().toString());
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void checkout_cartServiceDown_returns503AndCreatesNothing() {
        catalog.cartFails(Fault.CONNECTION_RESET_BY_PEER);

        var result = checkout("b1");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("The cart could not be read, try again");
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void checkout_cartBodyCutShort_returns503AndCreatesNothing() {
        catalog.cartFails(Fault.MALFORMED_RESPONSE_CHUNK);

        var result = checkout("b1");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("The cart could not be read, try again");
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void checkout_productDetailsFail_returns503AndCreatesNothing() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 1, new CartItem(p1.id(), 1)).productsFail(Fault.MALFORMED_RESPONSE_CHUNK);

        var result = checkout("b1");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("The product details could not be read, try again");
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void checkout_cartServiceSlow_returns503InUnder6Seconds() {
        catalog.cartIsSlow(3000);

        long start = System.nanoTime();
        var result = checkout("b1");
        var elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(elapsed).isLessThan(Duration.ofSeconds(6));
    }

    @Test
    void checkout_sendsServiceTokenToCatalog() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 1, new CartItem(p1.id(), 1)).products(p1);

        assertThat(checkout("b1")).hasStatusOk();

        var bearer = equalTo("Bearer " + CatalogStubs.TOKEN);
        server.verify(1, getRequestedFor(urlPathEqualTo("/internal/carts/b1")).withHeader("Authorization", bearer));
        server.verify(1, getRequestedFor(urlPathEqualTo("/internal/products")).withHeader("Authorization", bearer));
    }

    @Test
    void checkout_cartWith101Products_looksUpInChunks() {
        List<Product> all = IntStream.range(0, 101)
                .mapToObj(i -> product("P" + i, "1.00", shopA, "Shop A", "seller-a")).toList();
        catalog.cart("b1", 1, all.stream().map(p -> new CartItem(p.id(), 1)).toArray(CartItem[]::new))
                .productsWhenAsked(all.get(0).id(), all.subList(0, 100))
                .productsWhenAsked(all.get(100).id(), all.subList(100, 101));

        var result = checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders.length()").isEqualTo(1);
        server.verify(2, getRequestedFor(urlPathEqualTo("/internal/products")));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM order_lines", Integer.class)).isEqualTo(101);
    }

    // A price of 0.00 breaks ck_orders_total when the second order is written.
    @Test
    void checkout_secondOrderFailsToSave_createsNoOrderAndNoOutboxRow() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        var free = product("Free", "0.00", shopB, "Shop B", "seller-b");
        catalog.cart("b1", 1, new CartItem(p1.id(), 1), new CartItem(free.id(), 1)).products(p1, free);

        var result = checkout("b1");

        assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(orders.count()).isZero();
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void checkoutTwiceAtOnce_createsOrdersOnce() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 1, new CartItem(p1.id(), 1)).products(p1);

        var start = new CountDownLatch(1);
        List<MvcTestResult> results;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var running = IntStream.range(0, 2).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return checkout("b1");
            }, executor)).toList();
            start.countDown();
            results = running.stream().map(CompletableFuture::join).toList();
        }

        assertThat(results).allSatisfy(r -> assertThat(r).hasStatusOk());
        assertThat(checkoutId(results.get(0))).isEqualTo(checkoutId(results.get(1)));
        assertThat(orders.count()).isEqualTo(1);
    }

    @Test
    void checkout_sameCartVersionAgain_replaysTheSameOrders() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 7, new CartItem(p1.id(), 1)).products(p1);

        var first = checkout("b1");
        var second = checkout("b1");

        assertThat(first).hasStatusOk();
        assertThat(second).hasStatusOk();
        assertThat(second.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(first.getResponse().getHeader("Idempotent-Replayed")).isNull();
        assertThat(checkoutId(second)).isEqualTo(checkoutId(first));
        assertThat(orders.count()).isEqualTo(1);
        assertThat(orders.outbox("OrderPlaced")).hasSize(1);
    }

    @Test
    void checkout_sameKeyAfterCartCleared_replaysWithoutReadingTheCart() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 7, new CartItem(p1.id(), 1)).products(p1);
        var first = checkoutWithKey("b1", "k1");
        catalog.cart("b1", 8);

        var second = checkoutWithKey("b1", "k1");

        assertThat(first).hasStatusOk();
        assertThat(second).hasStatusOk();
        assertThat(checkoutId(second)).isEqualTo(checkoutId(first));
        assertThat(second.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        server.verify(1, getRequestedFor(urlPathEqualTo("/internal/carts/b1")));
    }

    @Test
    void checkout_differentKeysSameCartAtOnce_createsOrdersOnce() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 7, new CartItem(p1.id(), 1)).products(p1);

        var start = new CountDownLatch(1);
        List<MvcTestResult> results;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var running = IntStream.range(1, 3).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return checkoutWithKey("b1", "k" + i);
            }, executor)).toList();
            start.countDown();
            results = running.stream().map(CompletableFuture::join).toList();
        }

        assertThat(results).allSatisfy(r -> assertThat(r).hasStatusOk());
        assertThat(checkoutId(results.get(0))).isEqualTo(checkoutId(results.get(1)));
        assertThat(orders.count()).isEqualTo(1);
    }

    @Test
    void checkout_noKey_afterCartCleared_is422() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 7, new CartItem(p1.id(), 1)).products(p1);
        assertThat(checkout("b1")).hasStatusOk();
        catalog.cart("b1", 8);

        var result = checkout("b1");

        assertProblem(result, HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Cart is empty");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM checkouts", Integer.class)).isEqualTo(1);
    }

    @Test
    void replay_showsTheOrdersCurrentStatus() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 7, new CartItem(p1.id(), 1)).products(p1);
        assertThat(checkout("b1")).hasStatusOk();
        jdbcTemplate.update("UPDATE orders SET status = 'RESERVED', payment_deadline = now() + interval '15 minutes'");

        var replay = checkout("b1");

        assertThat(replay).hasStatusOk();
        assertThat(replay).bodyJson().extractingPath("$.orders[0].status").isEqualTo("RESERVED");
    }

    @Test
    void checkout_writesCartVersionIntoTheOrderAndItsEvents() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 42, new CartItem(p1.id(), 1)).products(p1);

        assertThat(checkout("b1")).hasStatusOk();

        assertThat(jdbcTemplate.queryForObject("SELECT cart_version FROM orders", Long.class)).isEqualTo(42L);
        assertThat(orders.outbox("OrderPlaced")).singleElement()
                .satisfies(row -> assertThat(row.<Integer>read("$.cartVersion")).isEqualTo(42));
    }

    @Test
    void checkout_badIdempotencyKey_is400() {
        var p1 = product("Mug", "10.00", shopA, "Shop A", "seller-a");
        catalog.cart("b1", 7, new CartItem(p1.id(), 1)).products(p1);

        assertProblem(checkoutWithKey("b1", "k".repeat(101)), HttpStatus.BAD_REQUEST);
        assertProblem(checkoutWithKey("b1", "has space"), HttpStatus.BAD_REQUEST);

        server.verify(0, getRequestedFor(urlPathEqualTo("/internal/carts/b1")));
        assertThat(orders.count()).isZero();
    }

    private Object checkoutId(MvcTestResult result) {
        try {
            return JsonPath.read(result.getResponse().getContentAsString(), "$.checkoutId");
        } catch (java.io.UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private MvcTestResult checkoutWithKey(String buyerId, String key) {
        return mvc.post().uri("/api/checkout").header("Idempotency-Key", key).with(buyer(buyerId)).exchange();
    }

    private Product product(String name, String price, UUID shopId, String shopName, String ownerId) {
        return new Product(UUID.randomUUID(), name, price, shopId, shopName, ownerId);
    }

    private MvcTestResult checkout(String buyerId) {
        return mvc.post().uri("/api/checkout").with(buyer(buyerId)).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
