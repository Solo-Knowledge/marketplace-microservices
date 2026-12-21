package com.marketplace.orderquery;

import static com.marketplace.orderquery.TestUsers.buyer;
import static com.marketplace.orderquery.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ShopSummaryTests {

    private static final Instant PLACED = Instant.parse("2026-12-01T03:00:00Z");
    private static final List<String> STATUSES = List.of("PENDING", "RESERVED", "PAYING", "PAID",
            "SELLER_CONFIRMED", "SHIPPING", "DELIVERED", "CANCELLED");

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

    private static Map<String, Object> line(UUID productId, String name, String unitPrice, int quantity) {
        return Map.of("productId", productId.toString(), "productName", name, "unitPrice", unitPrice,
                "quantity", quantity);
    }

    private UUID place(String sellerId, String status, String total, Instant createdAt,
            List<Map<String, Object>> lines) {
        UUID orderId = UUID.randomUUID();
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

    private UUID place(String status, Instant createdAt) {
        return place("s1", status, "20.00", createdAt, List.of(line(UUID.randomUUID(), "Áo", "10.00", 2)));
    }

    /** Placed, then paid at {@code paidAt}; the order is left PAID. */
    private UUID paid(String total, Instant createdAt, Instant paidAt, List<Map<String, Object>> lines) {
        UUID orderId = place("s1", "RESERVED", total, createdAt, lines);
        var overrides = new HashMap<String, Object>();
        overrides.put("shopId", shopId.toString());
        overrides.put("total", total);
        overrides.put("createdAt", createdAt.toString());
        overrides.put("lines", lines);
        overrides.put("updatedAt", paidAt.toString());
        OrderEvent event = json.readValue(OrderEvents.payload(orderId, "PAID", 1, overrides), OrderEvent.class);
        tx.executeWithoutResult(s -> projection.apply("OrderPaid", event));
        return orderId;
    }

    private UUID paid(String total, Instant paidAt) {
        return paid(total, PLACED, paidAt, List.of(line(UUID.randomUUID(), "Áo", "10.00", 2)));
    }

    private MvcTestResult summary(String query) {
        return summary("s1", query);
    }

    private MvcTestResult summary(String sellerId, String query) {
        return mvc.get().uri(URI.create("/api/seller/shops/" + shopId + "/orders/summary" + query))
                .with(seller(sellerId)).exchange();
    }

    private JsonNode body(MvcTestResult result) throws Exception {
        assertThat(result).hasStatusOk();
        return json.readTree(result.getResponse().getContentAsString());
    }

    private void assertAllZeros(JsonNode summary, int days) {
        assertThat(summary.get("statusCounts").propertyNames()).containsExactlyElementsOf(STATUSES);
        STATUSES.forEach(status -> assertThat(summary.get("statusCounts").get(status).asLong()).as(status).isZero());
        assertThat(summary.get("revenue").get("total").decimalValue()).isEqualByComparingTo("0");
        assertThat(summary.get("revenue").get("paidOrders").asLong()).isZero();
        assertThat(summary.get("revenue").get("byDay")).hasSize(days);
        assertThat(summary.get("topProducts")).isEmpty();
    }

    @Test
    void summary_ofAShopWithoutOrders_isAllZeros() throws Exception {
        var result = summary("?from=2026-12-01&to=2026-12-07");

        JsonNode node = body(result);
        assertAllZeros(node, 7);
        assertThat(result.getResponse().getContentAsString()).contains("\"total\":0.00");
        assertThat(node.get("from").asString()).isEqualTo("2026-12-01");
        assertThat(node.get("to").asString()).isEqualTo("2026-12-07");
    }

    @Test
    void summary_ofSomeoneElsesShop_isAllZeros() throws Exception {
        paid("20.00", Instant.parse("2026-12-02T03:00:00Z"));
        place("RESERVED", PLACED);

        assertAllZeros(body(summary("s2", "?from=2026-12-01&to=2026-12-07")), 7);
    }

    @Test
    void summary_countsEveryOrderByCurrentStatus_whateverTheRange() throws Exception {
        place("RESERVED", Instant.parse("2026-01-05T03:00:00Z"));
        place("RESERVED", PLACED);
        place("CANCELLED", PLACED);
        paid("20.00", Instant.parse("2026-12-02T03:00:00Z"));

        JsonNode counts = body(summary("?from=2026-12-10&to=2026-12-12")).get("statusCounts");

        assertThat(counts.get("RESERVED").asLong()).isEqualTo(2);
        assertThat(counts.get("CANCELLED").asLong()).isEqualTo(1);
        assertThat(counts.get("PAID").asLong()).isEqualTo(1);
        assertThat(counts.get("PENDING").asLong()).isZero();
    }

    @Test
    void summary_keepsAStatusItDoesNotKnow() throws Exception {
        place("RETURNED", PLACED);

        JsonNode counts = body(summary("?from=2026-12-01&to=2026-12-02")).get("statusCounts");

        assertThat(counts.get("RETURNED").asLong()).isEqualTo(1);
        assertThat(counts.propertyNames()).startsWith(STATUSES.toArray(String[]::new)).endsWith("RETURNED");
    }

    @Test
    void summary_revenueFallsOnTheVietnamDayOfPayment() throws Exception {
        paid("20.00", Instant.parse("2026-12-01T16:30:00Z"), Instant.parse("2026-12-01T17:10:00Z"),
                List.of(line(UUID.randomUUID(), "Áo", "10.00", 2)));

        JsonNode revenue = body(summary("?from=2026-12-01&to=2026-12-02")).get("revenue");

        assertThat(revenue.get("byDay").get(0).get("date").asString()).isEqualTo("2026-12-01");
        assertThat(revenue.get("byDay").get(0).get("total").decimalValue()).isEqualByComparingTo("0");
        assertThat(revenue.get("byDay").get(1).get("date").asString()).isEqualTo("2026-12-02");
        assertThat(revenue.get("byDay").get(1).get("total").decimalValue()).isEqualByComparingTo("20");
        assertThat(revenue.get("byDay").get(1).get("paidOrders").asLong()).isEqualTo(1);
        assertThat(revenue.get("total").decimalValue()).isEqualByComparingTo("20");
        assertThat(revenue.get("paidOrders").asLong()).isEqualTo(1);
    }

    @Test
    void summary_daysWithoutPayments_areZero() throws Exception {
        paid("20.00", Instant.parse("2026-12-02T03:00:00Z"));
        paid("30.00", Instant.parse("2026-12-04T03:00:00Z"));
        paid("5.00", Instant.parse("2026-12-04T05:00:00Z"));

        JsonNode byDay = body(summary("?from=2026-12-01&to=2026-12-05")).get("revenue").get("byDay");

        assertThat(byDay).hasSize(5);
        List<String> dates = new ArrayList<>();
        List<BigDecimal> totals = new ArrayList<>();
        byDay.forEach(day -> {
            dates.add(day.get("date").asString());
            totals.add(day.get("total").decimalValue());
        });
        assertThat(dates).containsExactly("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04", "2026-12-05");
        assertThat(totals).usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("0"), new BigDecimal("20"), new BigDecimal("0"),
                        new BigDecimal("35"), new BigDecimal("0"));
        assertThat(byDay.get(3).get("paidOrders").asLong()).isEqualTo(2);
    }

    @Test
    void summary_unpaidAndCancelledOrders_earnNothing() throws Exception {
        place("RESERVED", PLACED);
        place("CANCELLED", PLACED);

        JsonNode node = body(summary("?from=2026-12-01&to=2026-12-02"));

        assertThat(node.get("revenue").get("total").decimalValue()).isEqualByComparingTo("0");
        assertThat(node.get("revenue").get("paidOrders").asLong()).isZero();
        assertThat(node.get("topProducts")).isEmpty();
    }

    @Test
    void summary_topProducts_byQuantityThenRevenueThenName() throws Exception {
        Instant paidAt = Instant.parse("2026-12-02T03:00:00Z");
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        UUID d = UUID.randomUUID();
        UUID e = UUID.randomUUID();
        UUID f = UUID.randomUUID();
        // quantity 5: Zeta (revenue 50) ahead of Alpha (revenue 5); quantity 3: Beta and Gamma tie on both
        paid("200.00", PLACED, paidAt, List.of(line(a, "Zeta", "10.00", 5), line(b, "Alpha", "1.00", 5),
                line(c, "Gamma", "2.00", 3), line(d, "Beta", "2.00", 3), line(e, "Delta", "1.00", 2),
                line(f, "Epsilon", "1.00", 1)));

        JsonNode top = body(summary("?from=2026-12-01&to=2026-12-03")).get("topProducts");

        List<String> names = new ArrayList<>();
        top.forEach(product -> names.add(product.get("productName").asString()));
        assertThat(names).containsExactly("Zeta", "Alpha", "Beta", "Gamma", "Delta");
        assertThat(top.get(0).get("productId").asString()).isEqualTo(a.toString());
        assertThat(top.get(0).get("quantity").asLong()).isEqualTo(5);
        assertThat(top.get(0).get("revenue").decimalValue()).isEqualByComparingTo("50");
    }

    @Test
    void summary_topProductName_isTheNewestOrders() throws Exception {
        UUID product = UUID.randomUUID();
        Instant paidAt = Instant.parse("2026-12-05T03:00:00Z");
        paid("10.00", Instant.parse("2026-12-02T03:00:00Z"), paidAt, List.of(line(product, "Old name", "10.00", 1)));
        paid("10.00", Instant.parse("2026-12-03T03:00:00Z"), paidAt, List.of(line(product, "New name", "10.00", 1)));

        JsonNode top = body(summary("?from=2026-12-01&to=2026-12-07")).get("topProducts");

        assertThat(top).hasSize(1);
        assertThat(top.get(0).get("productName").asString()).isEqualTo("New name");
        assertThat(top.get(0).get("quantity").asLong()).isEqualTo(2);
    }

    @Test
    void summary_defaultsToTheLast30Days() throws Exception {
        JsonNode node = body(summary(""));

        LocalDate today = LocalDate.now(DayRange.ZONE);
        assertThat(node.get("to").asString()).isEqualTo(today.toString());
        assertThat(node.get("revenue").get("byDay")).hasSize(30);
        assertThat(LocalDate.parse(node.get("from").asString())).isEqualTo(LocalDate.parse(node.get("to").asString()).minusDays(29));
    }

    @Test
    void summary_invalidRange_returns400() throws Exception {
        String future = LocalDate.now(DayRange.ZONE).plusDays(5).toString();
        for (String query : List.of("?from=2025-01-01&to=2026-01-02", "?from=2026-12-02&to=2026-12-01", "?from=x",
                "?to=x", "?from=" + future, "?from=2026-02-30", "?from=%2B999999999-12-31")) {
            assertThat(summary(query)).as(query).hasStatus(HttpStatus.BAD_REQUEST)
                    .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        }
    }

    @Test
    void summary_366Days_isAccepted() throws Exception {
        JsonNode node = body(summary("?from=2025-12-01&to=2026-12-01"));

        assertThat(node.get("revenue").get("byDay")).hasSize(366);
    }

    @Test
    void summary_needsTheSellerRole() throws Exception {
        String path = "/api/seller/shops/" + shopId + "/orders/summary";

        assertThat(mvc.get().uri(path).with(buyer("b1")).exchange()).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri(path).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }
}
