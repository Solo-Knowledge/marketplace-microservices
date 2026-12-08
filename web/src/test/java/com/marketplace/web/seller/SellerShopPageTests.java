package com.marketplace.web.seller;

import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.ApiJson.validationProblemJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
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
class SellerShopPageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void shopsPage_listsOnlyMyShops() {
        api.expect(requestTo(startsWith(API + "/api/seller/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));

        var result = mvc.get().uri("/seller/shops").with(seller("s1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Shop A", "/seller/shops/" + SHOP_A + "/products",
                "/seller/shops/" + SHOP_A + "/orders");
        api.verify();
    }

    @Test
    void createShop_success_redirects() {
        api.expect(requestTo(API + "/api/shops")).andExpect(method(POST))
                .andExpect(content().json("{\"name\":\"Shop A\",\"slug\":\"shop-a\"}"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(APPLICATION_JSON)
                        .body(shopJson(SHOP_A, "Shop A")));

        var result = mvc.post().uri("/seller/shops").param("name", "Shop A").param("slug", "shop-a")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatus(HttpStatus.FOUND).hasRedirectedUrl("/seller/shops");
        api.verify();
    }

    @Test
    void createShop_duplicateSlug_redisplaysFormWithMessageAndValues() {
        api.expect(requestTo(API + "/api/shops")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(409, "Slug 'shop-a' is already taken")));
        api.expect(requestTo(startsWith(API + "/api/seller/shops")))
                .andRespond(withSuccess(pageJson(), APPLICATION_JSON));

        var result = mvc.post().uri("/seller/shops").param("name", "Shop A").param("slug", "shop-a")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Slug &#39;shop-a&#39; is already taken", "value=\"shop-a\"",
                "value=\"Shop A\"");
        api.verify();
    }

    @Test
    void createShop_invalidInput_showsFieldErrors() {
        api.expect(requestTo(API + "/api/shops")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(APPLICATION_PROBLEM_JSON)
                        .body(validationProblemJson("name", "must not be blank", "slug",
                                "must match \\\"^[a-z0-9]+(-[a-z0-9]+)*$\\\"")));
        api.expect(requestTo(startsWith(API + "/api/seller/shops")))
                .andRespond(withSuccess(pageJson(), APPLICATION_JSON));

        var result = mvc.post().uri("/seller/shops").param("name", "").param("slug", "Bad Slug")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("name: must not be blank", "slug: must match", "value=\"Bad Slug\"");
        api.verify();
    }

    @Test
    void renameShop_returnsUpdatedRow() {
        api.expect(requestTo(API + "/api/shops/" + SHOP_A)).andExpect(method(PUT))
                .andExpect(content().json("{\"name\":\"Mới\"}"))
                .andRespond(withSuccess(shopJson(SHOP_A, "Mới"), APPLICATION_JSON));

        var result = mvc.post().uri("/seller/shops/{id}/name", SHOP_A).param("name", "Mới")
                .header("HX-Request", "true").with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Mới").doesNotContain("<html");
        api.verify();
    }

    @Test
    void deleteShop_withProducts_showsAlert() {
        String detail = "Shop " + SHOP_A + " still has products; delete them first";
        api.expect(requestTo(API + "/api/shops/" + SHOP_A)).andExpect(method(DELETE))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(409, detail)));

        var result = mvc.delete().uri("/seller/shops/{id}", SHOP_A).header("HX-Request", "true")
                .with(seller("s1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk().hasHeader("HX-Retarget", "#alerts").hasHeader("HX-Reselect", "unset");
        assertThat(result).bodyText().contains(detail);
        api.verify();
    }
}
