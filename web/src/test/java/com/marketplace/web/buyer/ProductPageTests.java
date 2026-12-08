package com.marketplace.web.buyer;

import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.productJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.WebTestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.marketplace.web.MockApiServer;
import java.net.ConnectException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@MockApiServer
class ProductPageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void productsPage_sendsUserTokenAndRendersProducts() {
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/products")))
                .andExpect(header("Authorization", "Bearer token-b1"))
                .andRespond(withSuccess(pageJson(productJson(P1, SHOP_A, "Ấm trà", "19.99")), APPLICATION_JSON));

        var result = mvc.get().uri("/products").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Ấm trà", "19.99", "Shop A");
        api.verify();
    }

    @Test
    void productsPage_filtersByShopAndPage() {
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/products")))
                .andExpect(queryParam("shopId", SHOP_A.toString()))
                .andExpect(queryParam("page", "1"))
                .andExpect(queryParam("size", "20"))
                .andRespond(withSuccess(pageJson(1, 2, productJson(P1, SHOP_A, "Ấm trà", "19.99")),
                        APPLICATION_JSON));

        var result = mvc.get().uri("/products?shopId={shop}&page=1", SHOP_A).with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Trang 2 / 2");
        api.verify();
    }

    @Test
    void productDetail_unknownProduct_returns404Page() {
        api.expect(requestTo(API + "/api/products/" + P1))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(404, "Product " + P1 + " not found")));

        var result = mvc.get().uri("/products/{id}", P1).with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyText().contains("Product " + P1 + " not found");
    }

    @Test
    void productsPage_whenApiUnreachable_returns503WithMessage() {
        api.expect(requestTo(startsWith(API + "/api/shops"))).andRespond(withException(new ConnectException()));

        var result = mvc.get().uri("/products").with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyText().contains("Không kết nối được hệ thống");
    }

    @Test
    void apiUnauthorized_redirectsToLogin() {
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(401, "Full authentication is required")));

        var result = mvc.get().uri("/products").with(buyer("b1")).exchange();

        assertThat(result).hasStatus(HttpStatus.FOUND).hasRedirectedUrl("/oauth2/authorization/keycloak");
    }

    @Test
    void apiUnauthorized_onHtmxRequest_setsHxRedirect() {
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(401, "Full authentication is required")));

        var result = mvc.get().uri("/products").header("HX-Request", "true").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk().hasHeader("HX-Redirect", "/oauth2/authorization/keycloak");
    }
}
