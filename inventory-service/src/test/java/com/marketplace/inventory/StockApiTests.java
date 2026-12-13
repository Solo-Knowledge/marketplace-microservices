package com.marketplace.inventory;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/** The catalog (the monolith) and Keycloak's token endpoint are both played by one WireMock server. */
@SpringBootTest(properties = {
        TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.catalog.read-timeout=1s",
        "spring.security.oauth2.client.provider.keycloak.token-uri="
                + "${marketplace.catalog.url}/realms/marketplace/protocol/openid-connect/token"})
@AutoConfigureMockMvc
@EnableWireMock(@ConfigureWireMock(name = "catalog", baseUrlProperties = "marketplace.catalog.url"))
@Import(TestcontainersConfiguration.class)
class StockApiTests {

    static final String TOKEN_PATH = "/realms/marketplace/protocol/openid-connect/token";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("catalog")
    WireMockServer catalog;

    final UUID productId = UUID.randomUUID();
    final UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE stock_items, reservations");
        catalog.stubFor(post(TOKEN_PATH)
                .willReturn(okJson("{\"access_token\":\"t\",\"token_type\":\"Bearer\",\"expires_in\":300}")));
    }

    @Test
    void setStock_firstTime_createsStockItemWithShopFromCatalog() {
        productOwnedBy("seller-1");

        var result = setStock("seller-1", "{\"available\":7}");

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.available").isEqualTo(7);
        var stock = getStock(productId);
        assertThat(stock).hasStatusOk();
        assertThat(stock).bodyJson().extractingPath("$.shopId").isEqualTo(shopId.toString());
        assertThat(stock).bodyJson().extractingPath("$.available").isEqualTo(7);
    }

    @Test
    void setStock_secondTime_updatesTheSameRow() {
        productOwnedBy("seller-1");
        assertThat(setStock("seller-1", "{\"available\":7}")).hasStatusOk();

        assertThat(setStock("seller-1", "{\"available\":2}")).hasStatusOk();

        assertThat(getStock(productId)).bodyJson().extractingPath("$.available").isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM stock_items", Integer.class)).isEqualTo(1);
    }

    @Test
    void setStock_ofAnotherSellersProduct_returns403() {
        productOwnedBy("seller-1");

        assertProblem(setStock("seller-2", "{\"available\":7}"), HttpStatus.FORBIDDEN);

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM stock_items", Integer.class)).isZero();
    }

    @Test
    void setStock_unknownProduct_returns404AndCreatesNothing() {
        catalog.stubFor(get("/internal/products/" + productId).willReturn(notFound()));

        assertProblem(setStock("seller-1", "{\"available\":7}"), HttpStatus.NOT_FOUND);

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM stock_items", Integer.class)).isZero();
    }

    @Test
    void setStock_catalogSlow_returns503() {
        catalog.stubFor(get("/internal/products/" + productId)
                .willReturn(okJson(ownerJson("seller-1")).withFixedDelay(3000)));

        var result = setStock("seller-1", "{\"available\":7}");

        assertProblem(result, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Catalog is not responding");
    }

    @Test
    void setStock_sendsServiceTokenToCatalog() {
        productOwnedBy("seller-1");

        assertThat(setStock("seller-1", "{\"available\":7}")).hasStatusOk();

        catalog.verify(getRequestedFor(urlEqualTo("/internal/products/" + productId))
                .withHeader("Authorization", equalTo("Bearer t")));
    }

    @Test
    void getStock_neverSet_returns404() {
        assertProblem(getStock(UUID.randomUUID()), HttpStatus.NOT_FOUND);
    }

    @Test
    void setStock_negative_returns400WithFieldError() {
        productOwnedBy("seller-1");

        var result = setStock("seller-1", "{\"available\":-1}");

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("available");
    }

    @Test
    void setStock_asBuyer_returns403() {
        var result = mvc.put().uri("/api/inventory/{id}", productId)
                .with(jwt().jwt(token -> token.subject("b1")).authorities(new SimpleGrantedAuthority("ROLE_BUYER")))
                .contentType(APPLICATION_JSON).content("{\"available\":7}").exchange();

        assertProblem(result, HttpStatus.FORBIDDEN);
    }

    private void productOwnedBy(String ownerId) {
        catalog.stubFor(get("/internal/products/" + productId).willReturn(okJson(ownerJson(ownerId))));
    }

    private String ownerJson(String ownerId) {
        return "{\"productId\":\"%s\",\"shopId\":\"%s\",\"ownerId\":\"%s\",\"name\":\"ignored\"}"
                .formatted(productId, shopId, ownerId);
    }

    private MvcTestResult getStock(UUID id) {
        return mvc.get().uri("/api/inventory/{id}", id).exchange();
    }

    private MvcTestResult setStock(String sellerId, String body) {
        return mvc.put().uri("/api/inventory/{id}", productId)
                .with(jwt().jwt(token -> token.subject(sellerId))
                        .authorities(new SimpleGrantedAuthority("ROLE_SELLER")))
                .contentType(APPLICATION_JSON).content(body).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
