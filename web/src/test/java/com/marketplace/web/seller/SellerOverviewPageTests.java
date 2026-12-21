package com.marketplace.web.seller;

import static com.marketplace.web.ApiJson.dayJson;
import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.ApiJson.summaryJson;
import static com.marketplace.web.ApiJson.topProductJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.marketplace.web.MockApiServer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@MockApiServer
class SellerOverviewPageTests {

    static final UUID SHOP_A = SellerOrderPageTests.SHOP_A;
    static final String OVERVIEW = "/seller/shops/{id}/overview";
    static final String SUMMARY = API + "/api/seller/shops/" + SHOP_A + "/orders/summary";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void overview_showsFiguresAndLinksToFilteredOrders() {
        expectMyShops();
        api.expect(requestTo(startsWith(SUMMARY))).andRespond(withSuccess(summaryJson("2026-11-22", "2026-12-21",
                "1250.00", 42, dayJson("2026-12-20", "320.00", 9), topProductJson("Áo dài", 17, "850.00")),
                APPLICATION_JSON));

        var result = mvc.get().uri(OVERVIEW, SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Tổng quan · Shop A", "Chờ thanh toán", "Cần chuẩn bị", "1,250.00",
                "42 đơn", "Áo dài", "850.00", "Tính theo ngày trả tiền, giờ Việt Nam.",
                "/seller/shops/" + SHOP_A + "/orders?status=PAID")
                .doesNotContain("Đang giữ hàng");
        api.verify();
    }

    @Test
    void overview_hidesDaysWithoutPayments() throws Exception {
        expectMyShops();
        api.expect(requestTo(startsWith(SUMMARY))).andRespond(withSuccess(summaryJson("2026-12-19", "2026-12-21",
                "450.00", 12, dayJson("2026-12-19", "0.00", 0) + "," + dayJson("2026-12-20", "320.00", 9) + ","
                        + dayJson("2026-12-21", "130.00", 3)),
                APPLICATION_JSON));

        var result = mvc.get().uri(OVERVIEW, SHOP_A).with(seller("s1")).exchange();

        String body = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(body.split("<progress", -1)).hasSize(3);
        assertThat(body).contains("20/12", "21/12", "Ngày không có đơn trả tiền được ẩn.").doesNotContain("19/12");
    }

    @Test
    void overview_withoutSales_saysSo() {
        expectMyShops();
        api.expect(requestTo(startsWith(SUMMARY))).andRespond(withSuccess(summaryJson("2026-12-19", "2026-12-21",
                "0.00", 0, dayJson("2026-12-19", "0.00", 0) + "," + dayJson("2026-12-20", "0.00", 0)),
                APPLICATION_JSON));

        var result = mvc.get().uri(OVERVIEW, SHOP_A).with(seller("s1")).exchange();

        assertThat(result).bodyText().contains("Chưa có đơn nào được trả tiền trong khoảng này.")
                .doesNotContain("<progress");
    }

    @Test
    void overview_passesTheRange_andLeavesOutBlanks() {
        expectMyShops();
        api.expect(requestTo(startsWith(SUMMARY))).andExpect(queryParam("from", "2026-12-01"))
                .andExpect(request -> assertThat(request.getURI().getRawQuery()).doesNotContain("to="))
                .andRespond(withSuccess(summaryJson("2026-12-01", "2026-12-21", "0.00", 0, ""), APPLICATION_JSON));

        var result = mvc.get().uri(OVERVIEW + "?from=2026-12-01&to=", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        api.verify();
    }

    @Test
    void overview_defaultRange_fillsTheForm() {
        expectMyShops();
        api.expect(requestTo(startsWith(SUMMARY))).andRespond(withSuccess(summaryJson("2026-11-22", "2026-12-21",
                "0.00", 0, ""), APPLICATION_JSON));

        var result = mvc.get().uri(OVERVIEW, SHOP_A).with(seller("s1")).exchange();

        assertThat(result).bodyText().contains("value=\"2026-11-22\"", "value=\"2026-12-21\"");
    }

    @Test
    void overview_rejectedRange_showsTheReasonAndKeepsTheInput() {
        expectMyShops();
        api.expect(requestTo(startsWith(SUMMARY)))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(400, "from must not be after to")));

        var result = mvc.get().uri(OVERVIEW, SHOP_A).param("from", "2026-12-20").param("to", "2026-12-01")
                .with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("from must not be after to", "value=\"2026-12-20\"",
                "value=\"2026-12-01\"").doesNotContain("Doanh thu", "Bán chạy", "Cần chuẩn bị");
    }

    @Test
    void overview_ofShopThatIsNotMine_shows404() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops?")))
                .andRespond(withSuccess(pageJson(shopJson(UUID.randomUUID(), "Shop B")), APPLICATION_JSON));

        var result = mvc.get().uri(OVERVIEW, SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        api.verify();
    }

    @Test
    void overview_whenCatalogIsDown_stillShowsFigures() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops?")))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        api.expect(requestTo(startsWith(SUMMARY))).andRespond(withSuccess(summaryJson("2026-11-22", "2026-12-21",
                "100.00", 1, dayJson("2026-12-20", "100.00", 1)), APPLICATION_JSON));

        var result = mvc.get().uri(OVERVIEW, SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Tổng quan · " + SHOP_A, "100.00", SellerOrderController.CATALOG_DOWN);
        api.verify();
    }

    @Test
    void overview_needsTheSellerRole() {
        var result = mvc.get().uri(OVERVIEW, SHOP_A).with(com.marketplace.web.WebTestUsers.buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
    }

    private void expectMyShops() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops?")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));
    }
}
