package com.marketplace.web.security;

import static com.marketplace.web.WebTestUsers.buyer;
import static com.marketplace.web.WebTestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@AutoConfigureMockMvc
class WebSecurityTests {

    @Autowired
    MockMvcTester mvc;

    @Test
    void anonymous_isRedirectedToKeycloakLogin() {
        assertThat(mvc.get().uri("/").exchange()).hasStatus(HttpStatus.FOUND)
                .redirectedUrl().endsWith("/oauth2/authorization/keycloak");
    }

    @Test
    void buyer_home_redirectsToProducts() {
        assertThat(mvc.get().uri("/").with(buyer("b1")).exchange()).hasRedirectedUrl("/products");
    }

    @Test
    void seller_home_redirectsToSellerShops() {
        assertThat(mvc.get().uri("/").with(seller("s1")).exchange()).hasRedirectedUrl("/seller/shops");
    }

    @Test
    void buyer_sellerPages_return403() {
        assertThat(mvc.get().uri("/seller/shops").with(buyer("b1")).exchange()).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void seller_buyerPages_return403() {
        assertThat(mvc.get().uri("/cart").with(seller("s1")).exchange()).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void logout_redirectsToKeycloakEndSession() {
        var result = mvc.post().uri("/logout").with(buyer("b1")).with(csrf()).exchange();
        assertThat(result.getResponse().getRedirectedUrl())
                .startsWith("http://localhost:8180/realms/marketplace/protocol/openid-connect/logout")
                .contains("post_logout_redirect_uri=");
    }

    @Test
    void vendorAssets_arePublic() {
        assertThat(mvc.get().uri("/vendor/htmx.min.js").exchange()).hasStatusOk();
    }
}
