package com.marketplace.inventory;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.time.Duration;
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
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(properties = {
        TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD,
        "marketplace.inventory.flash-sale.clock-interval=200ms",
        "marketplace.catalog.read-timeout=1s",
        "spring.security.oauth2.client.provider.keycloak.token-uri="
                + "${marketplace.catalog.url}/realms/marketplace/protocol/openid-connect/token"})
@AutoConfigureMockMvc
@EnableWireMock(@ConfigureWireMock(name = "catalog", baseUrlProperties = "marketplace.catalog.url"))
@Import(TestcontainersConfiguration.class)
class FlashSaleClockTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    FlashSaleRepository saleRepository;

    @InjectWireMock("catalog")
    WireMockServer catalog;

    FlashSales sales;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE flash_sale_claims, flash_sale_counters, flash_sales, stock_items, reservations");
        catalog.stubFor(post(StockApiTests.TOKEN_PATH)
                .willReturn(okJson("{\"access_token\":\"t\",\"token_type\":\"Bearer\",\"expires_in\":300}")));
        sales = new FlashSales(jdbc, saleRepository);
    }

    @Test
    void sale_opensAtItsStart_andEndsAtItsEnd_returningWhatIsLeft() {
        UUID productId = sales.stockedProduct(50);
        productOwnedBy(productId);
        Instant now = Instant.now();
        var created = mvc.post().uri("/api/inventory/flash-sales")
                .with(jwt().jwt(token -> token.subject("seller1"))
                        .authorities(new SimpleGrantedAuthority("ROLE_SELLER")))
                .contentType(APPLICATION_JSON)
                .content("{\"productId\":\"%s\",\"price\":29.00,\"quota\":10,\"startsAt\":\"%s\",\"endsAt\":\"%s\"}"
                        .formatted(productId, now.plusSeconds(1), now.plusSeconds(3)))
                .exchange();
        assertThat(created).hasStatus(HttpStatus.CREATED);
        UUID id = jdbc.queryForObject("SELECT id FROM flash_sales WHERE product_id = ?", UUID.class, productId);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(column(id)).isEqualTo("OPEN"));
        await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> assertThat(column(id)).isEqualTo("ENDED"));
        assertThat(jdbc.queryForObject("SELECT remaining FROM flash_sales WHERE id = ?", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT available FROM stock_items WHERE product_id = ?", Integer.class,
                productId)).isEqualTo(50);
    }

    @Test
    void get_afterEndsAt_isEndedEvenBeforeTheJobRuns() {
        UUID productId = sales.stockedProduct(50);
        FlashSale sale = sales.openSale(productId, 10);
        // The column still says OPEN, the end has passed; the job has not seen it yet (or never will here).
        jdbc.update("UPDATE flash_sales SET ends_at = now() - interval '1 second', starts_at = now() - interval '1 hour', "
                + "status = 'OPEN' WHERE id = ?", sale.getId());

        var result = mvc.get().uri("/api/inventory/flash-sales/{id}", sale.getId()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("ENDED");
        assertThat(result).bodyJson().extractingPath("$.remaining").isEqualTo(0);
    }

    private String column(UUID id) {
        return jdbc.queryForObject("SELECT status FROM flash_sales WHERE id = ?", String.class, id);
    }

    private void productOwnedBy(UUID productId) {
        UUID shopId = jdbc.queryForObject("SELECT shop_id FROM stock_items WHERE product_id = ?", UUID.class, productId);
        catalog.stubFor(get("/internal/products/" + productId).willReturn(okJson(
                "{\"productId\":\"%s\",\"shopId\":\"%s\",\"ownerId\":\"seller1\"}".formatted(productId, shopId))));
    }
}
