package com.marketplace.web.buyer;

import static com.marketplace.web.ApiJson.orderDetailJson;
import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.productJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.buyer;
import static com.marketplace.web.WebTestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.marketplace.web.MockApiServer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@MockApiServer
class FlashSalePageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID SALE = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
    static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    static final String TOO_FAST = "Bạn thao tác quá nhanh, thử lại sau vài giây.";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void buyNow_redirectsToTheOrder() {
        api.expect(requestTo(API + "/api/flash-sales/" + SALE + "/orders")).andExpect(method(POST))
                .andExpect(header("Authorization", "Bearer token-b1"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(APPLICATION_JSON)
                        .body(orderDetailJson(ORDER, SHOP_A, "PENDING", null, "29000")));

        var result = mvc.post().uri("/flash-sales/{id}/buy?productId={p}", SALE, P1)
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatus(HttpStatus.FOUND).hasRedirectedUrl("/orders/" + ORDER + "?placed=1");
        api.verify();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SOLD_OUT|Đã hết suất. Suất có thể mở lại nếu người mua trước không thanh toán.",
            "SALE_NOT_OPEN|Đợt sale chưa bắt đầu hoặc đã kết thúc.",
            "ALREADY_USED|Bạn đã dùng lượt mua của đợt sale này."})
    void buyNow_refused_returnsToTheProductWithTheMessage(String code, String message) {
        api.expect(requestTo(API + "/api/flash-sales/" + SALE + "/orders")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(409, "Refused: " + code, code)));

        var result = mvc.post().uri("/flash-sales/{id}/buy?productId={p}", SALE, P1)
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatus(HttpStatus.FOUND).hasRedirectedUrl("/products/" + P1);
        assertThat(result).flash().containsEntry("alert", message);
        api.verify();
    }

    @Test
    void buyNow_tooFast_showsTheRateLimitMessage() {
        api.expect(requestTo(API + "/api/flash-sales/" + SALE + "/orders")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(429, "Too Many Requests")));

        var result = mvc.post().uri("/flash-sales/{id}/buy?productId={p}", SALE, P1)
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatus(HttpStatus.FOUND).hasRedirectedUrl("/products/" + P1);
        assertThat(result).flash().containsEntry("alert", TOO_FAST);
        api.verify();
    }

    @Test
    void buyNow_otherConflict_isLeftToTheErrorPage() {
        api.expect(requestTo(API + "/api/flash-sales/" + SALE + "/orders")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(409, "Something else went wrong")));

        var result = mvc.post().uri("/flash-sales/{id}/buy?productId={p}", SALE, P1)
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyText().contains("Something else went wrong");
    }

    @Test
    void productPage_showsTheAlertCarriedOverTheRedirect() {
        api.expect(requestTo(API + "/api/products/" + P1))
                .andRespond(withSuccess(productJson(P1, SHOP_A, "Trà Ô Long", "59000"), APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Nhà Trà")), APPLICATION_JSON));
        api.expect(requestTo(API + "/api/inventory/flash-sales?productId=" + P1))
                .andRespond(withSuccess("[]", APPLICATION_JSON));

        var result = mvc.get().uri("/products/{id}", P1).flashAttr("alert", TOO_FAST).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("role=\"alert\"", TOO_FAST);
    }

    @Test
    void buyNow_isForBuyersOnly() {
        var result = mvc.post().uri("/flash-sales/{id}/buy?productId={p}", SALE, P1)
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
        api.verify();
    }
}
