package com.marketplace.order;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static com.marketplace.order.Shopping.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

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

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CheckoutTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    Shopping shopping;

    @BeforeEach
    void setUp() {
        shopping = new Shopping(mvc, jdbcTemplate);
        shopping.clean();
    }

    @AfterEach
    void removeInjectedFailures() {
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS inject_conflict ON stock_items");
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS inject_failure ON orders");
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS lose_update, fail_insert");
        jdbcTemplate.execute("DROP SEQUENCE IF EXISTS attempts");
    }

    @Test
    void checkout_singleShop_paysAndEmptiesCart() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00", 5);
        shopping.addToCart("b1", product, 2);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.checkoutId").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.orders.length()").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.orders[0].orderId").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("PAID");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isNull();
        assertThat(result).bodyJson().extractingPath("$.orders[0].total").isEqualTo(20.00);
        assertThat(shopping.available(product)).isEqualTo(3);
        assertThat(shopping.reserved(product)).isZero();
        assertCartContains("b1");
    }

    @Test
    void checkout_twoShops_createsOneOrderPerShopWithSameCheckoutId() {
        var shopA = shopping.shop("s1");
        var shopB = shopping.shop("s2");
        shopping.addToCart("b1", shopping.product("s1", shopA, "10.00", 5), 1);
        shopping.addToCart("b1", shopping.product("s2", shopB, "7.00", 5), 2);
        shopping.addToCart("b1", shopping.product("s1", shopA, "3.00", 5), 1);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[*].shopId").asArray().containsExactly(shopA, shopB);
        assertThat(result).bodyJson().extractingPath("$.orders[*].total").asArray().containsExactly(13.0, 14.0);
        String checkoutId = read(result, "$.checkoutId");
        assertThat(jdbcTemplate.queryForList("SELECT DISTINCT checkout_id::text FROM orders", String.class))
                .containsExactly(checkoutId);
        assertThat(shopping.orderCount()).isEqualTo(2);
    }

    @Test
    void checkout_oneShopOutOfStock_otherShopStillPaid() {
        var soldOut = shopping.product("s1", shopping.shop("s1"), "10.00", 0);
        var inStock = shopping.product("s2", shopping.shop("s2"), "10.00", 5);
        shopping.addToCart("b1", soldOut, 1);
        shopping.addToCart("b1", inStock, 1);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("OUT_OF_STOCK");
        assertThat(result).bodyJson().extractingPath("$.orders[1].status").isEqualTo("PAID");
        assertThat(shopping.available(inStock)).isEqualTo(4);
        assertCartContains("b1", soldOut);
    }

    @Test
    void checkout_paymentDeclined_releasesStockAndCancels() {
        var product = shopping.product("s1", shopping.shop("s1"), "20000.00", 5);
        shopping.addToCart("b1", product, 2);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("PAYMENT_DECLINED");
        assertThat(shopping.available(product)).isEqualTo(5);
        assertThat(shopping.reserved(product)).isZero();
        assertThat(jdbcTemplate.queryForList("SELECT status FROM payments", String.class))
                .containsExactly("DECLINED");
        assertCartContains("b1", product);
    }

    @Test
    void checkout_usesPriceAtCheckoutTime() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00", 5);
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
        var kept = shopping.product("s1", shop, "10.00", 5);
        var deleted = shopping.product("s1", shop, "10.00", 5);
        shopping.addToCart("b1", kept, 1);
        shopping.addToCart("b1", deleted, 1);
        assertThat(mvc.delete().uri("/api/products/{id}", deleted).with(seller("s1")))
                .hasStatus(HttpStatus.NO_CONTENT);

        var result = shopping.checkout("b1");

        assertProblem(result, HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains(deleted).doesNotContain(kept);
        assertThat(shopping.orderCount()).isZero();
        assertThat(shopping.available(kept)).isEqualTo(5);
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
    void checkout_afterThreeWriteConflicts_stillSucceeds() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00", 5);
        shopping.addToCart("b1", product, 1);
        loseStockUpdates(3);

        var result = shopping.checkout("b1");

        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("PAID");
        assertThat(shopping.orderCount()).isEqualTo(1);
        assertThat(shopping.available(product)).isEqualTo(4);
    }

    @Test
    void checkout_whenConflictsPersist_cancelsWithContention() {
        var product = shopping.product("s1", shopping.shop("s1"), "10.00", 5);
        shopping.addToCart("b1", product, 1);
        loseStockUpdates(1000);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("CONTENTION");
        assertThat(jdbcTemplate.queryForObject("SELECT last_value FROM attempts", Long.class)).isEqualTo(4);
        assertThat(shopping.orderCount()).isEqualTo(1);
        assertThat(shopping.available(product)).isEqualTo(5);
        assertCartContains("b1", product);
    }

    @Test
    void checkout_unexpectedFailureForOneShop_doesNotLeavePaidItemsInCart() {
        var paid = shopping.product("s1", shopping.shop("s1"), "10.00", 5);
        var brokenShop = shopping.shop("s2");
        var broken = shopping.product("s2", brokenShop, "10.00", 5);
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

    // The next `count` updates of a stock row change nothing, which Hibernate reports exactly as it
    // reports another transaction having won the race.
    private void loseStockUpdates(int count) {
        jdbcTemplate.execute("CREATE SEQUENCE attempts");
        jdbcTemplate.execute(("CREATE FUNCTION lose_update() RETURNS trigger LANGUAGE plpgsql AS "
                + "$$ BEGIN IF nextval('attempts') <= %d THEN RETURN NULL; END IF; RETURN NEW; END $$")
                .formatted(count));
        jdbcTemplate.execute("CREATE TRIGGER inject_conflict BEFORE UPDATE ON stock_items "
                + "FOR EACH ROW EXECUTE FUNCTION lose_update()");
    }

    private void assertCartContains(String buyerId, String... productIds) {
        var cart = mvc.get().uri("/api/cart").with(buyer(buyerId)).exchange();
        assertThat(Shopping.<List<String>>read(cart, "$.items[*].productId")).containsExactly(productIds);
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
