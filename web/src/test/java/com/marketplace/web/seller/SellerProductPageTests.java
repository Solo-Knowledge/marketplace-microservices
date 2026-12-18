package com.marketplace.web.seller;

import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.productJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.ApiJson.validationProblemJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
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
class SellerProductPageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID OTHER_SHOP = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
    static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void productsPage_showsProductsWithStock() {
        expectMyShops();
        expectProducts();
        expectStock(P1, 5);
        expectStock(P2, 0);

        var result = mvc.get().uri("/seller/shops/{id}/products", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Shop A", "Ấm trà", "Chén", "value=\"5\"", "value=\"0\"",
                "href=\"/seller/products/" + P1 + "/flash-sales\">Tạo flash sale</a>");
        api.verify();
    }

    // Products come from the catalog service; an inventory outage must cost the stock column, not the page.
    @Test
    void inventoryUnavailable_stillShowsProductsWithStockUnknown() {
        expectMyShops();
        expectProducts();
        expectStock(P1, 5);
        api.expect(requestTo(API + "/api/inventory/" + P2))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(503, "Inventory is not responding, try again later")));

        var result = mvc.get().uri("/seller/shops/{id}/products", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Ấm trà", "value=\"5\"", "Chén", "Không lấy được tồn kho")
                .doesNotContain("Chưa đặt tồn kho");
        api.verify();
    }

    @Test
    void productWithoutStock_showsNotSetWithStockForm() {
        expectMyShops();
        expectProducts();
        expectStock(P1, 5);
        api.expect(requestTo(API + "/api/inventory/" + P2))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(404, "Stock item for product " + P2 + " not found")));

        var result = mvc.get().uri("/seller/shops/{id}/products", SHOP_A).with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        // A stock row only exists once the seller sets it for the first time.
        assertThat(result).bodyText().contains("Ấm trà", "value=\"5\"", "Chén", "Chưa đặt tồn kho",
                "hx-post=\"/seller/products/" + P2 + "/stock\"").doesNotContain("Đang khởi tạo");
        api.verify();
    }

    @Test
    void productsPage_ofShopNotMine_returns404() {
        expectMyShops();

        var result = mvc.get().uri("/seller/shops/{id}/products", OTHER_SHOP).with(seller("s1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        api.verify();
    }

    @Test
    void createProduct_invalidPrice_showsFieldError() {
        expectMyShops();
        api.expect(requestTo(API + "/api/products")).andExpect(method(POST))
                .andExpect(content().json("{\"shopId\":\"%s\",\"name\":\"Ấm\",\"price\":0}".formatted(SHOP_A)))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(APPLICATION_PROBLEM_JSON)
                        .body(validationProblemJson("price", "must be greater than or equal to 0.01")));
        api.expect(requestTo(startsWith(API + "/api/products"))).andExpect(method(GET))
                .andRespond(withSuccess(pageJson(), APPLICATION_JSON));

        var result = mvc.post().uri("/seller/shops/{id}/products", SHOP_A)
                .param("name", "Ấm").param("description", "").param("price", "0")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("price: must be greater than or equal to 0.01", "value=\"Ấm\"");
        api.verify();
    }

    @Test
    void setStock_sendsValueAndReturnsCell() {
        api.expect(requestTo(API + "/api/inventory/" + P1)).andExpect(method(PUT))
                .andExpect(content().json("{\"available\":7}"))
                .andRespond(withSuccess(stockJson(P1, 7), APPLICATION_JSON));

        var result = mvc.post().uri("/seller/products/{id}/stock", P1).param("available", "7")
                .header("HX-Request", "true").with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("value=\"7\"").doesNotContain("<html");
        api.verify();
    }

    @Test
    void setStock_ofAnotherSellersProduct_showsAlert() {
        String detail = "Product " + P1 + " belongs to another seller";
        api.expect(requestTo(API + "/api/inventory/" + P1)).andExpect(method(PUT))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(403, detail)));

        var result = mvc.post().uri("/seller/products/{id}/stock", P1).param("available", "7")
                .header("HX-Request", "true").with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk().hasHeader("HX-Retarget", "#alerts").hasHeader("HX-Reselect", "unset");
        assertThat(result).bodyText().contains(detail);
        api.verify();
    }

    private void expectMyShops() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));
    }

    private void expectProducts() {
        api.expect(requestTo(startsWith(API + "/api/products"))).andExpect(queryParam("shopId", SHOP_A.toString()))
                .andRespond(withSuccess(pageJson(productJson(P1, SHOP_A, "Ấm trà", "19.99"),
                        productJson(P2, SHOP_A, "Chén", "5.00")), APPLICATION_JSON));
    }

    private void expectStock(UUID productId, int available) {
        api.expect(requestTo(API + "/api/inventory/" + productId))
                .andRespond(withSuccess(stockJson(productId, available), APPLICATION_JSON));
    }

    static String stockJson(UUID productId, int available) {
        return "{\"productId\":\"%s\",\"shopId\":\"%s\",\"available\":%d}".formatted(productId, SHOP_A, available);
    }
}
