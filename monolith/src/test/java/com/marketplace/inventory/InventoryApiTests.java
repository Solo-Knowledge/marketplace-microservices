package com.marketplace.inventory;

import static com.marketplace.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.marketplace.TestcontainersConfiguration;
import com.marketplace.catalog.ProductCreated;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InventoryApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    TransactionTemplate transactions;

    String shopId;
    String productId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE products, shops, stock_items, event_publication");
        shopId = createdId(mvc.post().uri("/api/shops").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Shop\",\"slug\":\"inv-shop\"}").exchange());
        productId = createdId(mvc.post().uri("/api/products").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"shopId\":\"%s\",\"name\":\"P\",\"price\":1.00}".formatted(shopId)).exchange());
    }

    @Test
    void createProduct_eventuallyCreatesStockItemWithZero() {
        awaitStockItem();

        var result = getStock(productId);

        assertThat(result).bodyJson().extractingPath("$.available").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.shopId").isEqualTo(shopId);
    }

    @Test
    void setStock_byOwner_returns200() {
        awaitStockItem();

        var result = setStock("s1", "{\"available\":7}");

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.available").isEqualTo(7);
        assertThat(getStock(productId)).bodyJson().extractingPath("$.available").isEqualTo(7);
    }

    @Test
    void setStock_ofAnotherSellersProduct_returns403() {
        awaitStockItem();

        var result = setStock("s2", "{\"available\":7}");

        assertProblem(result, HttpStatus.FORBIDDEN);
        assertThat(getStock(productId)).bodyJson().extractingPath("$.available").isEqualTo(0);
    }

    @Test
    void setStock_negative_returns400WithFieldError() {
        awaitStockItem();

        var result = setStock("s1", "{\"available\":-1}");

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("available");
    }

    @Test
    void setStock_missingValue_returns400() {
        awaitStockItem();

        assertProblem(setStock("s1", "{}"), HttpStatus.BAD_REQUEST);
    }

    @Test
    void getStock_unknownProduct_returns404() {
        assertProblem(getStock(UUID.randomUUID().toString()), HttpStatus.NOT_FOUND);
    }

    @Test
    void eventPublication_isCompleted() {
        awaitStockItem();

        awaitAllPublicationsCompleted(1);
    }

    @Test
    void redeliveredEvent_keepsExistingStock() {
        awaitStockItem();
        assertThat(setStock("s1", "{\"available\":7}")).hasStatusOk();

        transactions.executeWithoutResult(status -> events.publishEvent(
                new ProductCreated(UUID.fromString(productId), UUID.fromString(shopId))));

        awaitAllPublicationsCompleted(2);
        assertThat(getStock(productId)).bodyJson().extractingPath("$.available").isEqualTo(7);
    }

    private void awaitStockItem() {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(getStock(productId)).hasStatusOk());
    }

    private void awaitAllPublicationsCompleted(int expected) {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM event_publication WHERE completion_date IS NOT NULL", Integer.class))
                .isEqualTo(expected));
    }

    private MvcTestResult getStock(String id) {
        return mvc.get().uri("/api/inventory/{id}", id).exchange();
    }

    private MvcTestResult setStock(String sellerId, String body) {
        return mvc.put().uri("/api/inventory/{id}", productId).with(seller(sellerId))
                .contentType(APPLICATION_JSON).content(body).exchange();
    }

    private static String createdId(MvcTestResult result) {
        assertThat(result).hasStatus(HttpStatus.CREATED);
        var location = result.getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }
}
