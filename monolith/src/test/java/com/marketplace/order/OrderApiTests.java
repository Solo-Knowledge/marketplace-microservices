package com.marketplace.order;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static com.marketplace.order.Shopping.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.TestcontainersConfiguration;
import java.util.UUID;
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
class OrderApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("remote")
    WireMockServer server;

    Shopping shopping;
    String shopId;
    String inStock;
    String soldOut;

    @BeforeEach
    void setUp() {
        shopping = new Shopping(mvc, jdbcTemplate);
        shopping.clean();
        var remote = new RemoteStubs(server).happyPath();
        shopId = shopping.shop("s1");
        inStock = shopping.product("s1", shopId, "10.00");
        soldOut = shopping.product("s1", shopId, "10.00");
        remote.outOfStock(soldOut);
    }

    @Test
    void listOrders_returnsOnlyMyOrdersNewestFirst() {
        var first = placeOrder("b1", inStock);
        placeOrder("b2", inStock);
        var second = placeOrder("b1", inStock);

        var result = mvc.get().uri("/api/orders").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(second, first);
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.content[0].status").isEqualTo("PAID");
    }

    // Client-supplied sorting is not offered here; it must neither reorder nor fail.
    @Test
    void listOrders_isPaged_andIgnoresSort() {
        var first = placeOrder("b1", inStock);
        placeOrder("b1", inStock);

        var result = mvc.get().uri("/api/orders?page=1&size=1&sort=nonsense").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(first);
        assertThat(result).bodyJson().extractingPath("$.totalPages").isEqualTo(2);
    }

    @Test
    void getOrder_ofOwnBuyer_showsLines() {
        var orderId = placeOrder("b1", inStock);

        var result = getOrder("b1", orderId);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.shopId").isEqualTo(shopId);
        assertThat(result).bodyJson().extractingPath("$.total").isEqualTo(10.00);
        assertThat(result).bodyJson().extractingPath("$.lines[0].productId").isEqualTo(inStock);
        assertThat(result).bodyJson().extractingPath("$.lines[0].productName").isEqualTo("Product");
        assertThat(result).bodyJson().extractingPath("$.lines[0].unitPrice").isEqualTo(10.00);
        assertThat(result).bodyJson().extractingPath("$.lines[0].quantity").isEqualTo(1);
    }

    @Test
    void getOrder_ofAnotherBuyer_returns404() {
        var orderId = placeOrder("b1", inStock);

        var result = getOrder("b2", orderId);

        assertProblem(result, HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Order " + orderId + " not found");
    }

    @Test
    void sellerListsOrdersOfOwnShop_filteredByStatus() {
        var paid = placeOrder("b1", inStock);
        var cancelled = placeOrder("b2", soldOut);

        var all = sellerOrders("s1", "");
        var onlyPaid = sellerOrders("s1", "?status=PAID");

        assertThat(all).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(cancelled, paid);
        assertThat(onlyPaid).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(paid);
        assertThat(onlyPaid).bodyJson().extractingPath("$.content[0].lines[0].productId").isEqualTo(inStock);
    }

    @Test
    void sellerListsOrders_withUnknownStatus_returns400() {
        assertProblem(sellerOrders("s1", "?status=LOST"), HttpStatus.BAD_REQUEST);
    }

    @Test
    void sellerListsOrdersOfAnotherShop_returns403() {
        placeOrder("b1", inStock);

        assertProblem(sellerOrders("s2", ""), HttpStatus.FORBIDDEN);
    }

    @Test
    void confirm_paidOrder_becomesSellerConfirmed() {
        var orderId = placeOrder("b1", inStock);

        var result = confirm("s1", orderId);

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("SELLER_CONFIRMED");
        assertThat(getOrder("b1", orderId)).bodyJson().extractingPath("$.status").isEqualTo("SELLER_CONFIRMED");
    }

    @Test
    void confirm_cancelledOrder_returns409() {
        var orderId = placeOrder("b1", soldOut);

        assertProblem(confirm("s1", orderId), HttpStatus.CONFLICT);
    }

    @Test
    void confirm_twice_returns409() {
        var orderId = placeOrder("b1", inStock);
        assertThat(confirm("s1", orderId)).hasStatusOk();

        assertProblem(confirm("s1", orderId), HttpStatus.CONFLICT);
    }

    @Test
    void confirm_byOtherSeller_returns403() {
        var orderId = placeOrder("b1", inStock);

        assertProblem(confirm("s2", orderId), HttpStatus.FORBIDDEN);
        assertThat(getOrder("b1", orderId)).bodyJson().extractingPath("$.status").isEqualTo("PAID");
    }

    @Test
    void confirm_unknownOrder_returns404() {
        assertProblem(confirm("s1", UUID.randomUUID().toString()), HttpStatus.NOT_FOUND);
    }

    private String placeOrder(String buyerId, String productId) {
        shopping.addToCart(buyerId, productId, 1);
        var result = shopping.checkout(buyerId);
        assertThat(result).hasStatusOk();
        // A cancelled line stays in the cart; remove it so the next order is only what it adds.
        assertThat(mvc.delete().uri("/api/cart/items/{id}", productId).with(buyer(buyerId)))
                .hasStatus(HttpStatus.NO_CONTENT);
        return read(result, "$.orders[0].orderId");
    }

    private MvcTestResult getOrder(String buyerId, String orderId) {
        return mvc.get().uri("/api/orders/{id}", orderId).with(buyer(buyerId)).exchange();
    }

    private MvcTestResult sellerOrders(String sellerId, String query) {
        return mvc.get().uri("/api/seller/shops/" + shopId + "/orders" + query).with(seller(sellerId)).exchange();
    }

    private MvcTestResult confirm(String sellerId, String orderId) {
        return mvc.post().uri("/api/orders/{id}/confirm", orderId).with(seller(sellerId)).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
