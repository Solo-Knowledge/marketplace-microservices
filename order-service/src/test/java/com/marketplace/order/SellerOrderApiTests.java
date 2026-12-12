package com.marketplace.order;

import static com.marketplace.order.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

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

@SpringBootTest(properties = MonolithStubs.TOKEN_URI)
@EnableWireMock(@ConfigureWireMock(name = "monolith", baseUrlProperties = {MonolithStubs.MONOLITH_URL, MonolithStubs.CART_URL}))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SellerOrderApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("monolith")
    WireMockServer server;

    Orders orders;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orders = new Orders(jdbcTemplate);
        orders.clean();
    }

    @Test
    void sellerList_filtersBySellerSnapshotAndStatus() {
        var paid = orders.insert("b1", shopId, "s1", OrderStatus.PAID).toString();
        var reserved = orders.insert("b2", shopId, "s1", OrderStatus.RESERVED).toString();
        orders.insert("b3", shopId, "s2", OrderStatus.PAID);
        orders.insert("b4", UUID.randomUUID(), "s1", OrderStatus.PAID);

        var all = list("s1", shopId, "");
        var onlyPaid = list("s1", shopId, "?status=PAID");

        assertThat(all).hasStatusOk();
        assertThat(all).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(reserved, paid);
        assertThat(onlyPaid).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(paid);
        assertThat(onlyPaid).bodyJson().extractingPath("$.content[0].lines[0].productName").isEqualTo("Product");
    }

    @Test
    void sellerList_ofSomeoneElsesShop_returnsEmptyPage() {
        orders.insert("b1", shopId, "s1", OrderStatus.PAID);

        var result = list("s2", shopId, "");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(0);
    }

    @Test
    void confirm_paidOrderByOwner_movesToSellerConfirmed_andPublishesOrderSellerConfirmed() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PAID);

        var result = confirm("s1", orderId);

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("SELLER_CONFIRMED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId))
                .isEqualTo("SELLER_CONFIRMED");
        var events = orders.outbox("OrderSellerConfirmed");
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().topic()).isEqualTo("order-events");
        assertThat(events.getFirst().key()).isEqualTo(orderId.toString());
        assertThat(events.getFirst().<String>read("$.orderId")).isEqualTo(orderId.toString());
        assertThat(events.getFirst().<String>read("$.status")).isEqualTo("SELLER_CONFIRMED");
        assertThat(events.getFirst().<String>read("$.sellerId")).isEqualTo("s1");
    }

    @Test
    void confirm_byAnotherSeller_returns404() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.PAID);

        assertProblem(confirm("s2", orderId), HttpStatus.NOT_FOUND);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId))
                .isEqualTo("PAID");
        assertThat(orders.outbox()).isEmpty();
    }

    @Test
    void confirm_unknownOrder_returns404() {
        assertProblem(confirm("s1", UUID.randomUUID()), HttpStatus.NOT_FOUND);
    }

    @Test
    void confirm_reservedOrder_returns409() {
        var orderId = orders.insert("b1", shopId, "s1", OrderStatus.RESERVED);

        assertProblem(confirm("s1", orderId), HttpStatus.CONFLICT);
        assertThat(orders.outbox()).isEmpty();
    }

    private MvcTestResult list(String sellerId, UUID shop, String query) {
        return mvc.get().uri("/api/seller/shops/" + shop + "/orders" + query).with(seller(sellerId)).exchange();
    }

    private MvcTestResult confirm(String sellerId, UUID orderId) {
        return mvc.post().uri("/api/orders/{id}/confirm", orderId).with(seller(sellerId)).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
