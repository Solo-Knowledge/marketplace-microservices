package com.marketplace.orderquery;

import static com.marketplace.orderquery.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SellerSearchTests {

    private static final Instant BASE = Instant.parse("2026-12-01T03:00:00Z");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    OrderProjection projection;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JsonMapper json;

    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM orders");
    }

    private UUID order(String status, String total, Instant createdAt, String... productNames) {
        return order("s1", status, total, createdAt, productNames);
    }

    private UUID order(String sellerId, String status, String total, Instant createdAt, String... productNames) {
        UUID orderId = UUID.randomUUID();
        List<Map<String, Object>> lines = java.util.Arrays.stream(productNames)
                .<Map<String, Object>>map(name -> Map.of("productId", UUID.randomUUID().toString(),
                        "productName", name, "unitPrice", "1.00", "quantity", 1))
                .toList();
        var overrides = new HashMap<String, Object>();
        overrides.put("shopId", shopId.toString());
        overrides.put("sellerId", sellerId);
        overrides.put("total", total);
        overrides.put("createdAt", createdAt.toString());
        overrides.put("lines", lines);
        OrderEvent event = json.readValue(OrderEvents.payload(orderId, status, 0, overrides), OrderEvent.class);
        tx.executeWithoutResult(s -> projection.apply("OrderPlaced", event));
        return orderId;
    }

    private UUID order(String name) {
        return order("PAID", "20.00", BASE, name);
    }

    private MvcTestResult search(String query) {
        return search("s1", query);
    }

    private MvcTestResult search(String sellerId, String query) {
        // a URI, not a template: the query is already percent-encoded and must not be encoded again
        return mvc.get().uri(java.net.URI.create("/api/seller/shops/" + shopId + "/orders" + query)).with(seller(sellerId)).exchange();
    }

    private void assertIds(MvcTestResult result, UUID... ids) {
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray()
                .containsExactlyInAnyOrder((Object[]) java.util.Arrays.stream(ids).map(UUID::toString).toArray());
    }

    @Test
    void search_ignoresAccentsAndCase() {
        var dress = order("Áo dài lụa");
        var phone = order("Điện thoại");

        assertIds(search("?q=ao%20DAI"), dress);
        assertIds(search("?q=%C3%A1o"), dress);
        assertIds(search("?q=dien"), phone);
        // "Điện" in NFD: Đ has no decomposition; ệ is e + dot below + circumflex
        assertIds(search("?q=%C4%90ie%CC%A3%CC%82n"), phone);
    }

    @Test
    void search_needsEveryWord_acrossLines() {
        var both = order("PAID", "20.00", BASE, "Áo dài", "Mũ len");

        assertIds(search("?q=len%20ao"), both);
        assertIds(search("?q=ao%20giay"));
    }

    @Test
    void search_wildcardsAreLiteral() {
        var first = order("Giảm 50% a_b c\\d");
        order("Khác");

        assertIds(search("?q=%25"), first);
        assertIds(search("?q=%EF%BC%85"), first);
        assertIds(search("?q=_"), first);
        assertIds(search("?q=%5C"), first);
    }

    @Test
    void search_blankQuery_isNoFilter() {
        var a = order("Áo dài");
        var b = order("Mũ len");

        assertIds(search("?q=%20%20"), a, b);
    }

    @Test
    void search_hostileInput_isNever500() {
        var dress = order("Áo dài");

        assertIds(search("?q=ao%00dai"), dress);
        assertThat(search("?minTotal=1e999999999")).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(search("?from=%2B999999999-12-31")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void search_dayBoundsAreVietnamDays() {
        order("PAID", "20.00", Instant.parse("2026-12-01T16:59:59Z"), "Áo");
        var second = order("PAID", "20.00", Instant.parse("2026-12-01T17:00:00Z"), "Áo");

        assertIds(search("?from=2026-12-02&to=2026-12-02"), second);
    }

    @Test
    void search_totalBoundsAreInclusive() {
        var ten = order("PAID", "10.00", BASE, "Áo");
        var twenty = order("PAID", "20.00", BASE, "Áo");
        order("PAID", "30.00", BASE, "Áo");

        assertIds(search("?minTotal=10&maxTotal=20"), ten, twenty);
    }

    @Test
    void search_combinesWithStatus_andPages() {
        var paid = new java.util.ArrayList<UUID>();
        for (int i = 0; i < 3; i++) {
            paid.add(order("PAID", "20.00", BASE.plusSeconds(i * 10L), "Áo dài"));
        }
        order("RESERVED", "20.00", BASE.plusSeconds(100), "Áo dài");

        var result = search("?q=ao&status=PAID&size=2");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$.totalPages").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray()
                .containsExactly(paid.get(2).toString(), paid.get(1).toString());
    }

    @Test
    void search_neverShowsAnotherSellersOrders() {
        order("Áo dài");

        var result = search("s2", "?q=ao");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(0);
    }

    @Test
    void search_invalidParameters_return400() {
        for (String query : List.of("?from=2026-02-30", "?from=x", "?from=2026-12-02&to=2026-12-01",
                "?minTotal=-1", "?minTotal=20&maxTotal=10", "?q=" + "a".repeat(101), "?status=NOPE")) {
            var result = search(query);
            assertThat(result).as(query).hasStatus(HttpStatus.BAD_REQUEST)
                    .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        }
    }
}
