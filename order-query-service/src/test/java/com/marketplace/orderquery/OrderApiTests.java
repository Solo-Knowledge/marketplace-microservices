package com.marketplace.orderquery;

import static com.marketplace.orderquery.TestUsers.buyer;
import static com.marketplace.orderquery.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
class OrderApiTests {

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

    /** Loads one order through the projection, as the Kafka listener would. */
    private UUID order(String buyerId, UUID shop, String sellerId, String status, long createdOffsetSeconds) {
        return order(UUID.randomUUID(), buyerId, shop, sellerId, status, createdOffsetSeconds, Map.of());
    }

    private UUID order(UUID orderId, String buyerId, UUID shop, String sellerId, String status,
            long createdOffsetSeconds, Map<String, Object> extra) {
        var overrides = new java.util.HashMap<String, Object>(extra);
        overrides.put("buyerId", buyerId);
        overrides.put("shopId", shop.toString());
        overrides.put("sellerId", sellerId);
        overrides.putIfAbsent("createdAt", BASE.plusSeconds(createdOffsetSeconds).toString());
        String payload = OrderEvents.payload(orderId, status, 0, overrides);
        OrderEvent event = json.readValue(payload, OrderEvent.class);
        tx.executeWithoutResult(s -> projection.apply("OrderPlaced", event));
        return orderId;
    }

    @Test
    void list_returnsOnlyMyOrdersNewestFirst() {
        var first = order("b1", shopId, "s1", "PAID", 0).toString();
        order("b2", shopId, "s1", "PAID", 10);
        var second = order("b1", shopId, "s1", "PENDING", 20).toString();

        var result = mvc.get().uri("/api/orders").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(second, first);
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.content[0].status").isEqualTo("PENDING");
        assertThat(result).bodyJson().extractingPath("$.content[0].shopName").isEqualTo("Shop");
    }

    @Test
    void get_someoneElsesOrder_returns404() {
        var orderId = order("b1", shopId, "s1", "PAID", 0);

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b2")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Order " + orderId + " not found");
    }

    @Test
    void get_unknownOrder_returns404() {
        var orderId = UUID.randomUUID();

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Order " + orderId + " not found");
    }

    @Test
    void get_includesShopNameDeadlineAndFailure() {
        var orderId = order(UUID.randomUUID(), "b1", shopId, "s1", "RESERVED", 0,
                Map.of("paymentDeadline", "2026-12-09T08:15:00Z", "paymentFailure", "INSUFFICIENT_FUNDS"));

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.shopName").isEqualTo("Shop");
        assertThat(result).bodyJson().extractingPath("$.paymentDeadline").isEqualTo("2026-12-09T08:15:00Z");
        assertThat(result).bodyJson().extractingPath("$.paymentFailure").isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(result).bodyJson().extractingPath("$.lines[0].productName").isEqualTo("Áo dài");
        assertThat(result).bodyJson().extractingPath("$.lines[0].lineTotal").isEqualTo(20.00);
    }

    @Test
    void detail_hasTheFieldsOfTheOldApiPlusTimeline() {
        var orderId = order("b1", shopId, "s1", "PAID", 0);

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1")).exchange();

        assertThat(keys(result, "$")).containsExactlyInAnyOrder("id", "checkoutId", "flashSaleId", "shopId",
                "shopName", "status", "cancelReason", "total", "paymentDeadline", "paymentFailure", "trackingCode",
                "createdAt", "updatedAt", "lines", "timeline");
        assertThat(keys(result, "$.lines[0]")).containsExactlyInAnyOrder("productId", "productName", "unitPrice",
                "quantity", "lineTotal");
    }

    @Test
    void detail_timelineIsOrderedByVersion() {
        var orderId = UUID.randomUUID();
        applyVersion(orderId, "OrderPaymentStarted", "PAYING", 2);
        applyVersion(orderId, "OrderPlaced", "PENDING", 0);
        applyVersion(orderId, "OrderReserved", "RESERVED", 1);

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.timeline[*].type").asArray()
                .containsExactly("OrderPlaced", "OrderReserved", "OrderPaymentStarted");
        assertThat(keys(result, "$.timeline[0]")).containsExactlyInAnyOrder("type", "status", "cancelReason",
                "paymentFailure", "trackingCode", "at");
        assertThat(result).bodyJson().extractingPath("$.timeline[1].at").isEqualTo("2026-12-01T03:01:00Z");
        assertThat(result).bodyJson().extractingPath("$.timeline[2].status").isEqualTo("PAYING");
    }

    private void applyVersion(UUID orderId, String type, String status, long version) {
        String payload = OrderEvents.payload(orderId, status, version, Map.of());
        OrderEvent event = json.readValue(payload, OrderEvent.class);
        tx.executeWithoutResult(s -> projection.apply(type, event));
    }

    @Test
    void summary_hasExactlyTheFieldsOfTheOldApi() {
        order("b1", shopId, "s1", "PAID", 0);

        var result = mvc.get().uri("/api/orders").with(buyer("b1")).exchange();

        assertThat(keys(result, "$.content[0]")).containsExactlyInAnyOrder("id", "checkoutId", "flashSaleId",
                "shopId", "shopName", "status", "cancelReason", "total", "paymentDeadline", "paymentFailure",
                "trackingCode", "createdAt");
    }

    @Test
    void lines_keepTheirOrder() {
        var p1 = UUID.randomUUID();
        var p2 = UUID.randomUUID();
        var p3 = UUID.randomUUID();
        var lines = List.of(
                Map.of("productId", p3.toString(), "productName", "Zeta", "unitPrice", "1.00", "quantity", 1),
                Map.of("productId", p1.toString(), "productName", "Alpha", "unitPrice", "2.00", "quantity", 2),
                Map.of("productId", p2.toString(), "productName", "Mid", "unitPrice", "3.00", "quantity", 3));
        var orderId = order(UUID.randomUUID(), "b1", shopId, "s1", "PAID", 0, Map.of("lines", lines));

        var result = mvc.get().uri("/api/orders/{id}", orderId).with(buyer("b1")).exchange();

        assertThat(result).bodyJson().extractingPath("$.lines[*].productName").asArray()
                .containsExactly("Zeta", "Alpha", "Mid");
        assertThat(result).bodyJson().extractingPath("$.lines[*].productId").asArray()
                .containsExactly(p3.toString(), p1.toString(), p2.toString());
    }

    @Test
    void list_sameCreatedAt_pagesDoNotOverlap() {
        Set<String> expected = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            expected.add(order("b1", shopId, "s1", "PAID", 0).toString());
        }

        Set<String> seen = new HashSet<>();
        int total = 0;
        for (int page = 0; page < 3; page++) {
            var result = mvc.get().uri("/api/orders?size=2&page=" + page).with(buyer("b1")).exchange();
            assertThat(result).hasStatusOk();
            List<String> ids = json.readValue(body(result), Page.class).ids();
            total += ids.size();
            seen.addAll(ids);
        }

        assertThat(total).isEqualTo(5);
        assertThat(seen).isEqualTo(expected);
    }

    @Test
    void list_sizeAboveLimit_isCappedAt100() {
        var result = mvc.get().uri("/api/orders?size=1000").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.size").isEqualTo(100);
    }

    @Test
    void list_ignoresTheSortParameter() {
        var older = order("b1", shopId, "s1", "PAID", 0).toString();
        var newer = order("b1", shopId, "s1", "PAID", 10).toString();
        order("b1", shopId, "s1", "PAID", 5);

        var result = mvc.get().uri("/api/orders?sort=total,asc").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[0].id").isEqualTo(newer);
        assertThat(result).bodyJson().extractingPath("$.content[2].id").isEqualTo(older);
    }

    @Test
    void sellerList_filtersBySellerSnapshotAndStatus() {
        var paid = order("b1", shopId, "s1", "PAID", 0).toString();
        var reserved = order("b2", shopId, "s1", "RESERVED", 10).toString();
        order("b3", shopId, "s2", "PAID", 20);
        order("b4", UUID.randomUUID(), "s1", "PAID", 30);

        var all = sellerList("s1", shopId, "");
        var onlyPaid = sellerList("s1", shopId, "?status=PAID");

        assertThat(all).hasStatusOk();
        assertThat(all).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(reserved, paid);
        assertThat(all).bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(keys(all, "$.content[0]")).doesNotContain("timeline");
        assertThat(onlyPaid).bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(paid);
        assertThat(onlyPaid).bodyJson().extractingPath("$.content[0].lines[0].productName").isEqualTo("Áo dài");
    }

    @Test
    void sellerList_ofSomeoneElsesShop_returnsEmptyPage() {
        order("b1", shopId, "s1", "PAID", 0);

        var result = sellerList("s2", shopId, "");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(0);
    }

    @Test
    void sellerList_unknownStatus_returns400() {
        var result = sellerList("s1", shopId, "?status=NOPE");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    @Test
    void roles_areEnforced() {
        var orderId = order("b1", shopId, "s1", "PAID", 0);

        assertThat(mvc.get().uri("/api/orders").exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(mvc.get().uri("/api/orders").with(seller("s1")).exchange()).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/seller/shops/{id}/orders", shopId).with(buyer("b1")).exchange())
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.post().uri("/api/orders/{id}/pay", orderId).with(buyer("b1")).exchange())
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    private MvcTestResult sellerList(String sellerId, UUID shop, String query) {
        return mvc.get().uri("/api/seller/shops/" + shop + "/orders" + query).with(seller(sellerId)).exchange();
    }

    private static String body(MvcTestResult result) {
        return result.getResponse().getContentAsByteArray().length == 0 ? "" : new String(
                result.getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private Set<String> keys(MvcTestResult result, String path) {
        var node = json.readTree(body(result));
        for (String part : path.replace("$", "").split("\\.")) {
            if (part.isEmpty()) {
                continue;
            }
            if (part.endsWith("[0]")) {
                node = node.get(part.substring(0, part.length() - 3)).get(0);
            } else {
                node = node.get(part);
            }
        }
        Set<String> names = new HashSet<>();
        node.propertyNames().forEach(names::add);
        return names;
    }

    /** Just the ids of a page response. */
    record Page(List<Row> content) {
        record Row(String id) {
        }

        List<String> ids() {
            return content.stream().map(Row::id).toList();
        }
    }
}
