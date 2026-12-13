package com.marketplace.inventory;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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

@SpringBootTest(properties = {
        TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.catalog.read-timeout=1s",
        "spring.security.oauth2.client.provider.keycloak.token-uri="
                + "${marketplace.catalog.url}/realms/marketplace/protocol/openid-connect/token"})
@AutoConfigureMockMvc
@EnableWireMock(@ConfigureWireMock(name = "catalog", baseUrlProperties = "marketplace.catalog.url"))
@Import(TestcontainersConfiguration.class)
class FlashSaleApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    FlashSaleRepository saleRepository;

    @InjectWireMock("catalog")
    WireMockServer catalog;

    FlashSales sales;
    UUID shopId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE flash_sale_claims, flash_sale_counters, flash_sales, stock_items, reservations");
        catalog.stubFor(post(StockApiTests.TOKEN_PATH)
                .willReturn(okJson("{\"access_token\":\"t\",\"token_type\":\"Bearer\",\"expires_in\":300}")));
        sales = new FlashSales(jdbc, saleRepository);
    }

    @Test
    void create_movesQuotaFromAvailable() {
        UUID productId = stocked(50, "seller1");

        var result = create("seller1", body(productId, 10, hours(1), hours(2)));

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SCHEDULED");
        assertThat(result).bodyJson().extractingPath("$.remaining").isEqualTo(10);
        assertThat(result).bodyJson().extractingPath("$.quota").isEqualTo(10);
        assertThat(mvc.get().uri("/api/inventory/{id}", productId).exchange())
                .bodyJson().extractingPath("$.available").isEqualTo(40);
    }

    @Test
    void create_notEnoughStock_is422_andStockUnchanged() {
        UUID productId = stocked(5, "seller1");

        var result = create("seller1", body(productId, 10, hours(1), hours(2)));

        assertProblem(result, HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Not enough stock: 5 available");
        assertThat(available(productId)).isEqualTo(5);
    }

    @Test
    void create_noStockRow_is422() {
        UUID productId = UUID.randomUUID();
        productOwnedBy(productId, "seller1");

        assertProblem(create("seller1", body(productId, 10, hours(1), hours(2))), HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void create_secondActiveSaleForProduct_is409() {
        UUID productId = stocked(50, "seller1");
        assertThat(create("seller1", body(productId, 10, hours(1), hours(2)))).hasStatus(HttpStatus.CREATED);

        var result = create("seller1", body(productId, 5, hours(3), hours(4)));

        assertProblem(result, HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("Product %s already has a flash sale".formatted(productId));
        assertThat(available(productId)).isEqualTo(40);
    }

    @Test
    void create_otherSellersProduct_is403() {
        UUID productId = stocked(50, "seller1");

        assertProblem(create("seller2", body(productId, 10, hours(1), hours(2))), HttpStatus.FORBIDDEN);
        assertThat(available(productId)).isEqualTo(50);
    }

    @Test
    void create_startsInThePast_is422() {
        UUID productId = stocked(50, "seller1");

        assertProblem(create("seller1", body(productId, 10, hours(-1), hours(2))), HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(available(productId)).isEqualTo(50);
    }

    @Test
    void create_endsBeforeItStarts_is422() {
        UUID productId = stocked(50, "seller1");

        assertProblem(create("seller1", body(productId, 10, hours(2), hours(1))), HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void create_quotaOutOfRange_is400() {
        UUID productId = stocked(5000, "seller1");

        assertProblem(create("seller1", body(productId, 0, hours(1), hours(2))), HttpStatus.BAD_REQUEST);
        assertProblem(create("seller1", body(productId, 1001, hours(1), hours(2))), HttpStatus.BAD_REQUEST);
    }

    @Test
    void create_asBuyer_is403_andAnonymous_is401() {
        UUID productId = stocked(50, "seller1");
        String body = body(productId, 10, hours(1), hours(2));

        var asBuyer = mvc.post().uri("/api/inventory/flash-sales")
                .with(jwt().jwt(token -> token.subject("b1")).authorities(new SimpleGrantedAuthority("ROLE_BUYER")))
                .contentType(APPLICATION_JSON).content(body).exchange();
        var anonymous = mvc.post().uri("/api/inventory/flash-sales")
                .contentType(APPLICATION_JSON).content(body).exchange();

        assertProblem(asBuyer, HttpStatus.FORBIDDEN);
        assertProblem(anonymous, HttpStatus.UNAUTHORIZED);
    }

    @Test
    void list_byProduct_showsScheduledAndOpenOnly() {
        UUID productId = stocked(50, "seller1");
        FlashSale ended = sales.openSale(productId, 5);
        jdbc.update("UPDATE flash_sales SET status = 'ENDED', remaining = 0 WHERE id = ?", ended.getId());
        assertThat(create("seller1", body(productId, 10, hours(1), hours(2)))).hasStatus(HttpStatus.CREATED);

        var result = mvc.get().uri("/api/inventory/flash-sales?productId={id}", productId).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.length()").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$[0].status").isEqualTo("SCHEDULED");
    }

    @Test
    void get_unknown_is404() {
        assertProblem(mvc.get().uri("/api/inventory/flash-sales/{id}", UUID.randomUUID()).exchange(),
                HttpStatus.NOT_FOUND);
    }

    private UUID stocked(int available, String ownerId) {
        UUID productId = sales.stockedProduct(available);
        jdbc.update("UPDATE stock_items SET shop_id = ? WHERE product_id = ?", shopId, productId);
        productOwnedBy(productId, ownerId);
        return productId;
    }

    private void productOwnedBy(UUID productId, String ownerId) {
        catalog.stubFor(get("/internal/products/" + productId).willReturn(okJson(
                "{\"productId\":\"%s\",\"shopId\":\"%s\",\"ownerId\":\"%s\"}".formatted(productId, shopId, ownerId))));
    }

    private int available(UUID productId) {
        return jdbc.queryForObject("SELECT available FROM stock_items WHERE product_id = ?", Integer.class, productId);
    }

    private static Instant hours(int h) {
        return Instant.now().plus(h, ChronoUnit.HOURS);
    }

    private static String body(UUID productId, int quota, Instant startsAt, Instant endsAt) {
        return "{\"productId\":\"%s\",\"price\":29.00,\"quota\":%d,\"startsAt\":\"%s\",\"endsAt\":\"%s\"}"
                .formatted(productId, quota, startsAt, endsAt);
    }

    private MvcTestResult create(String sellerId, String body) {
        return mvc.post().uri("/api/inventory/flash-sales")
                .with(jwt().jwt(token -> token.subject(sellerId))
                        .authorities(new SimpleGrantedAuthority("ROLE_SELLER")))
                .contentType(APPLICATION_JSON).content(body).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
