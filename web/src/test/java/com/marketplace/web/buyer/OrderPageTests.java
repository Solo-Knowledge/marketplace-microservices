package com.marketplace.web.buyer;

import static com.marketplace.web.ApiJson.orderDetailJson;
import static com.marketplace.web.ApiJson.orderSummaryJson;
import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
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
class OrderPageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-0000000000f1");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void ordersPage_listsOrdersWithLabels() {
        api.expect(requestTo(startsWith(API + "/api/orders")))
                .andRespond(withSuccess(pageJson(orderSummaryJson(ORDER, SHOP_A, "PAID", null, "19.99")),
                        APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));

        var result = mvc.get().uri("/orders").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đã thanh toán", "Shop A", "19.99");
        api.verify();
    }

    @Test
    void orderPage_ofAnotherBuyer_shows404() {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(404, "Order " + ORDER + " not found")));

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyText().contains("Order " + ORDER + " not found");
        api.verify();
    }

    @Test
    void statusFragment_pendingOrder_keepsPolling() {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, "PENDING", null, "19.99"), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}/status", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("hx-trigger=\"every 3s\"", "Đang xử lý");
    }

    @Test
    void statusFragment_paidOrder_stopsPolling() {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, "PAID", null, "19.99"), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}/status", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đã thanh toán").doesNotContain("hx-trigger");
    }

    @Test
    void orderPage_withUnknownStatus_showsRawValue() {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, "SHIPPING", null, "19.99"), APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("SHIPPING", "Ấm trà", "Shop A");
    }
}
