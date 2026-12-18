package com.marketplace.web.seller;

import static com.marketplace.web.ApiJson.orderDetailJson;
import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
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
class SellerOrderPageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID PAID = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    static final UUID CANCELLED = UUID.fromString("00000000-0000-0000-0000-0000000000f2");
    static final String CONFIRM_BUTTON = ">Đã chuẩn bị hàng</button>";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void ordersPage_showsConfirmButtonOnlyForPaid() throws Exception {
        expectMyShops();
        api.expect(requestTo(startsWith(API + "/api/seller/shops/" + SHOP_A + "/orders")))
                .andRespond(withSuccess(pageJson(orderDetailJson(PAID, SHOP_A, "PAID", null, "40.00"),
                        orderDetailJson(CANCELLED, SHOP_A, "CANCELLED", "OUT_OF_STOCK", "20.00")), APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops/{id}/orders", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        String body = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(body).contains("Ấm trà", "Đã huỷ", "Hết hàng");
        assertThat(body.split(CONFIRM_BUTTON, -1)).hasSize(2);
        api.verify();
    }

    @Test
    void ordersPage_passesStatusFilter() {
        expectMyShops();
        api.expect(requestTo(startsWith(API + "/api/seller/shops/" + SHOP_A + "/orders")))
                .andExpect(queryParam("status", "PAID"))
                .andRespond(withSuccess(pageJson(), APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops/{id}/orders?status=PAID", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        api.verify();
    }

    @Test
    void confirm_returnsRowWithNewStatus() {
        api.expect(requestTo(API + "/api/orders/" + PAID + "/confirm")).andExpect(method(POST))
                .andRespond(withSuccess(orderDetailJson(PAID, SHOP_A, "SELLER_CONFIRMED", null, "40.00"),
                        APPLICATION_JSON));

        var result = mvc.post().uri("/seller/orders/{id}/confirm", PAID).header("HX-Request", "true")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đã chuẩn bị hàng").doesNotContain(CONFIRM_BUTTON, "<html");
        api.verify();
    }

    @Test
    void confirm_whenNotPaid_showsAlert() {
        String detail = "Order " + CANCELLED + " is CANCELLED; only a PAID order can be confirmed";
        api.expect(requestTo(API + "/api/orders/" + CANCELLED + "/confirm")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(409, detail)));

        var result = mvc.post().uri("/seller/orders/{id}/confirm", CANCELLED).header("HX-Request", "true")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk().hasHeader("HX-Retarget", "#alerts").hasHeader("HX-Reselect", "unset");
        assertThat(result).bodyText().contains(detail);
        api.verify();
    }

    @Test
    void filterOffersReservedAndPaying() {
        expectMyShops();
        api.expect(requestTo(startsWith(API + "/api/seller/shops/" + SHOP_A + "/orders")))
                .andRespond(withSuccess(pageJson(), APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops/{id}/orders", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).bodyText().contains("value=\"RESERVED\"", "value=\"PAYING\"", "Chờ thanh toán",
                "Đang thanh toán");
    }

    // The catalog lives in its own service; orders do not. Its outage must not take the seller's orders away.
    @Test
    void ordersPage_whenCatalogIsDown_stillListsOrders_withShopNameFromTheOrders() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops?")))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        api.expect(requestTo(startsWith(API + "/api/seller/shops/" + SHOP_A + "/orders")))
                .andRespond(withSuccess(pageJson(orderDetailJson(PAID, SHOP_A, "PAID", null, "40.00")),
                        APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops/{id}/orders", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đơn hàng của Shop A", "Ấm trà", CONFIRM_BUTTON,
                SellerOrderController.CATALOG_DOWN);
        api.verify();
    }

    @Test
    void ordersPage_whenCatalogIsDownAndNoOrders_showsShopId() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops?")))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        api.expect(requestTo(startsWith(API + "/api/seller/shops/" + SHOP_A + "/orders")))
                .andRespond(withSuccess(pageJson(), APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops/{id}/orders", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đơn hàng của " + SHOP_A, "Chưa có đơn nào.");
        api.verify();
    }

    // When the catalog answers, it still decides which shops are the seller's.
    @Test
    void ordersPage_ofShopThatIsNotMine_shows404() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops?")))
                .andRespond(withSuccess(pageJson(shopJson(UUID.randomUUID(), "Shop B")), APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops/{id}/orders", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        api.verify();
    }

    @Test
    void filterOffersShippingAndDelivered() {
        expectMyShops();
        api.expect(requestTo(startsWith(API + "/api/seller/shops/" + SHOP_A + "/orders")))
                .andRespond(withSuccess(pageJson(), APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops/{id}/orders", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).bodyText().contains("value=\"SHIPPING\"", "value=\"DELIVERED\"", "Đang giao", "Đã giao");
    }

    private void expectMyShops() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops?")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));
    }
}
