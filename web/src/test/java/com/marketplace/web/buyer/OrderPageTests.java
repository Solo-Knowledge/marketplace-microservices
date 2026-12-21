package com.marketplace.web.buyer;

import static com.marketplace.web.ApiJson.fromFlashSale;
import static com.marketplace.web.ApiJson.orderDetailJson;
import static com.marketplace.web.ApiJson.orderSummaryJson;
import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.timelineEntryJson;
import static com.marketplace.web.ApiJson.withTimeline;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.MockApiServer.API;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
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
    void ordersPage_listsOrdersWithLabels_andShopNameFromTheOrder() {
        // No /api/shops expectation: the list must not need the catalog service, a lookup would fail the request.
        api.expect(requestTo(startsWith(API + "/api/orders")))
                .andRespond(withSuccess(pageJson(orderSummaryJson(ORDER, SHOP_A, "PAID", null, "19.99")),
                        APPLICATION_JSON));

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

    private void expectOrderMissing() {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(404, "Order " + ORDER + " not found")));
    }

    @Test
    void placedOrder_notInTheReadModelYet_showsWaitingPageThatReloads() {
        expectOrderMissing();

        var result = mvc.get().uri("/orders/{id}?placed=1", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).hasHeader("Refresh", "1; url=/orders/" + ORDER + "?placed=2");
        assertThat(result).bodyText().contains("Đang ghi nhận đơn");
    }

    @Test
    void placedOrder_stillMissingAfterTenTries_shows404() {
        expectOrderMissing();

        var result = mvc.get().uri("/orders/{id}?placed=10", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).doesNotContainHeader("Refresh");
    }

    @Test
    void placedOrder_found_showsTheOrderPage() {
        expectOrder("PAID", null, null);

        var result = mvc.get().uri("/orders/{id}?placed=3", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).doesNotContainHeader("Refresh");
        assertThat(result).bodyText().contains("Đã thanh toán");
    }

    @Test
    void placedOrder_apiDown_isNotTreatedAsWaiting() {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(503, "Unavailable")));

        var result = mvc.get().uri("/orders/{id}?placed=1", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).doesNotContainHeader("Refresh");
    }

    @Test
    void statusPoll_orderNotInTheReadModelYet_changesNothing() {
        expectOrderMissing();

        var result = mvc.get().uri("/orders/{id}/status", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(result).doesNotContainHeader("HX-Retarget");
    }

    @Test
    void statusFragment_pendingOrder_keepsPolling() {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, "PENDING", null, "19.99"), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}/status", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("hx-trigger=\"every 3s\"", "Đang giữ hàng");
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
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, "SOMETHING_NEW", null, "19.99"), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("SOMETHING_NEW", "Ấm trà", "Shop A");
    }

    private void expectShipped(String status, String trackingCode) {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, status, null, "19.99", null, null,
                        trackingCode), APPLICATION_JSON));
    }

    @Test
    void shippingOrder_showsTrackingCode() {
        expectShipped("SHIPPING", "MP3F9A0C21BE");

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đang giao", "Mã vận đơn: MP3F9A0C21BE");
    }

    @Test
    void orderPage_rendersTheStatusOnce() throws Exception {
        // The poll's answer is a fragment of its own; the full page must not render it a second time.
        expectShipped("SHIPPING", "MP3F9A0C21BE");

        var body = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange()
                .getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(body.split("class=\"order-poll\"", -1)).hasSize(2);
        assertThat(body.split("Mã vận đơn: MP3F9A0C21BE", -1)).hasSize(2);
    }

    @Test
    void deliveredOrder_showsTrackingCode() {
        expectShipped("DELIVERED", "MP3F9A0C21BE");

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).bodyText().contains("Đã giao", "Mã vận đơn: MP3F9A0C21BE");
    }

    @Test
    void paidOrder_showsNoTrackingLine() {
        expectShipped("PAID", null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).bodyText().contains("Đã thanh toán").doesNotContain("Mã vận đơn");
    }

    private static final String DEADLINE = "2026-12-09T08:15:00Z";

    private void expectOrder(String status, String deadline, String failure) {
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, status, null, "19.99", deadline, failure),
                        APPLICATION_JSON));
    }

    @Test
    void reservedOrder_showsPayAndCancelButtons() {
        expectOrder("RESERVED", DEADLINE, null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Chờ thanh toán", ">Thanh toán</button>", ">Huỷ đơn</button>",
                "/orders/" + ORDER + "/pay", "/orders/" + ORDER + "/cancel");
    }

    @Test
    void reservedOrder_rendersDeadlineAsIsoInstant() {
        expectOrder("RESERVED", DEADLINE, null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).bodyText().contains("data-deadline=\"2026-12-09T08:15:00Z\"", "để thanh toán");
    }

    @Test
    void reservedOrderWithFailure_showsLastFailure() {
        expectOrder("RESERVED", DEADLINE, "INSUFFICIENT_FUNDS");

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).bodyText().contains("Lần thanh toán trước không thành công: ví không đủ tiền");
    }

    @Test
    void reservedOrderWithoutFailure_hidesFailureLine() {
        expectOrder("RESERVED", DEADLINE, null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).bodyText().doesNotContain("Lần thanh toán trước");
    }

    @Test
    void payingOrder_showsNoButtons() {
        expectOrder("PAYING", null, null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).bodyText().contains("Đang thanh toán…")
                .doesNotContain(">Thanh toán</button>", ">Huỷ đơn</button>", "data-deadline=\"");
    }

    @Test
    void pay_callsApiAndShowsPaying() {
        api.expect(requestTo(API + "/api/orders/" + ORDER + "/pay")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(APPLICATION_JSON)
                        .body(orderDetailJson(ORDER, SHOP_A, "PAYING", null, "19.99", DEADLINE, null)));

        var result = mvc.post().uri("/orders/{id}/pay", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đang thanh toán…").doesNotContain(">Thanh toán</button>", "<html");
        api.verify();
    }

    @Test
    void pay_api409_showsTheApiMessage() {
        String detail = "Order " + ORDER + " is not waiting for payment";
        api.expect(requestTo(API + "/api/orders/" + ORDER + "/pay")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(409, detail)));

        var result = mvc.post().uri("/orders/{id}/pay", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk().hasHeader("HX-Retarget", "#alerts");
        assertThat(result).bodyText().contains(detail);
        api.verify();
    }

    @Test
    void cancel_callsApiAndShowsCancelled() {
        api.expect(requestTo(API + "/api/orders/" + ORDER + "/cancel")).andExpect(method(POST))
                .andRespond(withSuccess(orderDetailJson(ORDER, SHOP_A, "CANCELLED", "BUYER_CANCELLED", "19.99",
                        DEADLINE, null), APPLICATION_JSON));

        var result = mvc.post().uri("/orders/{id}/cancel", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đã huỷ", "Bạn đã huỷ đơn").doesNotContain(">Huỷ đơn</button>", "<html");
        api.verify();
    }

    /** The element that polls must not own the buttons, or every poll would replace them. */
    @Test
    void reservedOrder_pollingElementDoesNotContainTheButtons() throws Exception {
        expectOrder("RESERVED", DEADLINE, null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        String body = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        int pollStart = body.indexOf("hx-trigger=\"every 3s\"");
        assertThat(pollStart).isPositive();
        // The element carrying the poll is a span around the status text, not a block that wraps the buttons.
        assertThat(body.substring(body.lastIndexOf('<', pollStart))).startsWith("<span");
        int pollEnd = body.indexOf("</span>", pollStart);
        assertThat(body.substring(pollStart, pollEnd)).doesNotContain("<button", "hx-post");
        assertThat(body.indexOf(">Thanh toán</button>")).isGreaterThan(pollEnd);
    }

    @Test
    void statusPoll_unchangedStatus_doesNotResendTheButtons() {
        expectOrder("RESERVED", DEADLINE, null);

        var result = mvc.get().uri("/orders/{id}/status?seen=RESERVED:", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Chờ thanh toán", "hx-trigger=\"every 3s\"")
                .doesNotContain("<button", "hx-swap-oob");
    }

    @Test
    void statusPoll_changedStatus_swapsTheActionsOutOfBand() {
        expectOrder("PAYING", DEADLINE, null);

        var result = mvc.get().uri("/orders/{id}/status?seen=RESERVED:", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).bodyText().contains("Đang thanh toán…", "hx-swap-oob=\"outerHTML\"",
                "id=\"order-actions-" + ORDER + "\"").doesNotContain("<button");
    }

    @Test
    void order_fromAFlashSale_isLabelled() {
        UUID sale = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
        api.expect(requestTo(API + "/api/orders/" + ORDER))
                .andRespond(withSuccess(fromFlashSale(orderDetailJson(ORDER, SHOP_A, "RESERVED", null, "29000",
                        DEADLINE, null), sale), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Flash sale", "Chờ thanh toán", "data-deadline=\"" + DEADLINE + "\"");
    }

    @Test
    void order_fromTheCart_hasNoFlashSaleLabel() {
        expectOrder("RESERVED", DEADLINE, null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().doesNotContain("Flash sale");
    }

    @Test
    void orderPage_takesShopNameFromTheOrder() {
        expectOrder("PAID", null, null);   // no /api/shops/** expectation: a lookup would fail the request

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Shop A");
        api.verify();
    }

    private static String twoEntries(String status) {
        return withTimeline(orderDetailJson(ORDER, SHOP_A, status, null, "19.99"),
                timelineEntryJson("OrderPlaced", "PENDING", null, null, null, "2026-12-02T09:30:00Z"),
                timelineEntryJson("OrderReserved", "RESERVED", null, null, null, "2026-12-02T09:31:00Z"));
    }

    @Test
    void orderPage_showsTheTimeline() throws Exception {
        api.expect(requestTo(API + "/api/orders/" + ORDER)).andRespond(withSuccess(twoEntries("RESERVED"), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Dòng thời gian", "id=\"order-timeline-" + ORDER + "\"",
                "02/12/2026 16:30", "Đã đặt hàng", "02/12/2026 16:31", "Đã giữ hàng");
        String body = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(body.indexOf("Đã đặt hàng")).isLessThan(body.indexOf("Đã giữ hàng"));
    }

    @Test
    void orderPage_withoutTimeline_stillRenders() {
        expectOrder("PAID", null, null);

        var result = mvc.get().uri("/orders/{id}", ORDER).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Ấm trà");
    }

    @Test
    void statusPoll_whenStatusMoved_alsoSendsTheTimeline() {
        api.expect(requestTo(API + "/api/orders/" + ORDER)).andRespond(withSuccess(twoEntries("RESERVED"), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}/status?seen=PENDING:", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).bodyText().contains("id=\"order-timeline-" + ORDER + "\"", "hx-swap-oob=\"outerHTML\"",
                "Đã giữ hàng");
    }

    @Test
    void statusPoll_whenNothingMoved_sendsNoTimeline() {
        api.expect(requestTo(API + "/api/orders/" + ORDER)).andRespond(withSuccess(twoEntries("RESERVED"), APPLICATION_JSON));

        var result = mvc.get().uri("/orders/{id}/status?seen=RESERVED:", ORDER).header("HX-Request", "true")
                .with(buyer("b1")).exchange();

        assertThat(result).bodyText().doesNotContain("order-timeline-", "Đã đặt hàng");
    }
}
