package com.marketplace.web.seller;

import static com.marketplace.web.ApiJson.flashSaleJson;
import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.productJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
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
class SellerFlashSalePageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID OTHER_SHOP = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
    static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID SALE = UUID.fromString("00000000-0000-0000-0000-0000000000e1");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void form_showsTheProductAndTheFields() {
        expectProduct(SHOP_A);
        expectMyShops();

        var result = mvc.get().uri("/seller/products/{id}/flash-sales", P1).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Trà Ô Long", "Shop A", "name=\"price\"", "name=\"quota\"",
                "name=\"startsAt\"", "name=\"endsAt\"", "type=\"datetime-local\"",
                "action=\"/seller/products/" + P1 + "/flash-sales\"");
        api.verify();
    }

    @Test
    void form_ofAnotherSellersProduct_returns404() {
        expectProduct(OTHER_SHOP);
        expectMyShops();

        var result = mvc.get().uri("/seller/products/{id}/flash-sales", P1).with(seller("s1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        api.verify();
    }

    @Test
    void createSale_convertsLocalTimeToInstant() {
        expectProduct(SHOP_A);
        expectMyShops();
        // 20:00 in Vietnam (+07:00) is 13:00 UTC.
        api.expect(requestTo(API + "/api/inventory/flash-sales")).andExpect(method(POST))
                .andExpect(content().json("""
                        {"productId":"%s","price":29000,"quota":10,
                         "startsAt":"2026-12-20T13:00:00Z","endsAt":"2026-12-20T14:30:00Z"}""".formatted(P1)))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(APPLICATION_JSON)
                        .body(flashSaleJson(SALE, P1, SHOP_A, "29000", 10, 10, "2026-12-20T13:00:00Z",
                                "2026-12-20T14:30:00Z", "SCHEDULED")));

        var result = mvc.post().uri("/seller/products/{id}/flash-sales", P1)
                .param("price", "29000").param("quota", "10")
                .param("startsAt", "2026-12-20T20:00").param("endsAt", "2026-12-20T21:30")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatus(HttpStatus.FOUND).hasRedirectedUrl("/seller/shops/" + SHOP_A + "/products");
        api.verify();
    }

    @Test
    void createSale_rejected_showsTheErrorNextToTheForm() {
        String detail = "Not enough stock for a quota of 10";
        expectProduct(SHOP_A);
        expectMyShops();
        api.expect(requestTo(API + "/api/inventory/flash-sales")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(422, detail)));

        var result = mvc.post().uri("/seller/products/{id}/flash-sales", P1)
                .param("price", "29000").param("quota", "10")
                .param("startsAt", "2026-12-20T20:00").param("endsAt", "2026-12-20T21:30")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("role=\"alert\"", detail, "value=\"29000\"", "value=\"10\"",
                "value=\"2026-12-20T20:00\"", "value=\"2026-12-20T21:30\"");
        api.verify();
    }

    @Test
    void createSale_withATimeThatIsNotADate_showsTheErrorWithoutCallingTheApi() {
        expectProduct(SHOP_A);
        expectMyShops();

        var result = mvc.post().uri("/seller/products/{id}/flash-sales", P1)
                .param("price", "29000").param("quota", "10")
                .param("startsAt", "").param("endsAt", "2026-12-20T21:30")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("role=\"alert\"", "startsAt:");
        api.verify();
    }

    private void expectProduct(UUID shopId) {
        api.expect(requestTo(API + "/api/products/" + P1))
                .andRespond(withSuccess(productJson(P1, shopId, "Trà Ô Long", "59000"), APPLICATION_JSON));
    }

    private void expectMyShops() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));
    }
}
