package com.marketplace.catalog;

import static com.marketplace.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.jayway.jsonpath.JsonPath;
import com.marketplace.TestcontainersConfiguration;
import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    String shopA;
    String shopB;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE products, shops");
        shopA = createShop("shop-a");
        shopB = createShop("shop-b");
    }

    @Test
    void createProduct_returns201() throws UnsupportedEncodingException {
        var result = post(productJson(shopA, "Keyboard", "19.99"));

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result.getResponse().getHeader("Location")).matches(".*/api/products/[0-9a-f-]{36}");
        assertThat(result).bodyJson().extractingPath("$.shopId").isEqualTo(shopA);
        Number price = JsonPath.read(result.getResponse().getContentAsString(), "$.price");
        assertThat(new BigDecimal(price.toString())).isEqualByComparingTo("19.99");
    }

    @Test
    void createProduct_forUnknownShop_returns404() {
        var result = post(productJson(UUID.randomUUID().toString(), "Keyboard", "19.99"));

        assertProblem(result, HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains("Shop");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "12.345", "1000000000000.00"})
    void createProduct_withInvalidPrice_returns400(String price) {
        var result = post(productJson(shopA, "Keyboard", price));

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("price");
    }

    @Test
    void createProduct_withoutShopId_returns400() {
        var result = post("{\"name\":\"Keyboard\",\"price\":19.99}");

        assertProblem(result, HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors[*].field").asArray().contains("shopId");
    }

    @Test
    void getProduct_unknownId_returns404() {
        var id = UUID.randomUUID();

        var result = mvc.get().uri("/api/products/{id}", id).exchange();

        assertProblem(result, HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Product " + id + " not found");
    }

    @Test
    void listProducts_filtersByShopId() {
        createProduct(shopA, "One", "1.00");
        createProduct(shopA, "Two", "2.00");
        createProduct(shopB, "Three", "3.00");

        var result = mvc.get().uri("/api/products?shopId={id}", shopA).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.content[*].shopId").asArray()
                .containsExactly(shopA, shopA);
    }

    @Test
    void listProducts_sortsByPriceDesc() {
        createProduct(shopA, "Cheap", "1.00");
        createProduct(shopA, "Expensive", "30.00");
        createProduct(shopB, "Middle", "5.00");

        var result = mvc.get().uri("/api/products?sort=price,desc").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.content[*].name").asArray()
                .containsExactly("Expensive", "Middle", "Cheap");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-price", "class"})
    void listProducts_withMalformedSort_returns400(String sort) {
        var request = mvc.get().uri("/api/products").param("shopId", shopA).param("sort", sort);

        assertProblem(request.exchange(), HttpStatus.BAD_REQUEST);
    }

    @Test
    void updateProduct_replacesFieldsKeepsShop() throws UnsupportedEncodingException {
        var created = post(productJson(shopA, "Keyboard", "19.99")).getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");
        Instant createdUpdatedAt = Instant.parse(JsonPath.read(created, "$.updatedAt"));

        var result = mvc.put().with(seller("s1")).uri("/api/products/{id}", id).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Mouse\",\"description\":\"Wireless\",\"price\":25.50}").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.name").isEqualTo("Mouse");
        assertThat(result).bodyJson().extractingPath("$.description").isEqualTo("Wireless");
        assertThat(result).bodyJson().extractingPath("$.price").isEqualTo(25.50);
        assertThat(result).bodyJson().extractingPath("$.shopId").isEqualTo(shopA);
        String updatedAt = JsonPath.read(result.getResponse().getContentAsString(), "$.updatedAt");
        assertThat(Instant.parse(updatedAt)).isAfter(createdUpdatedAt);
    }

    @Test
    void deleteProduct_returns204_thenGetReturns404() {
        var id = createProduct(shopA, "Keyboard", "19.99");

        assertThat(mvc.delete().with(seller("s1")).uri("/api/products/{id}", id)).hasStatus(HttpStatus.NO_CONTENT);
        assertProblem(mvc.get().uri("/api/products/{id}", id).exchange(), HttpStatus.NOT_FOUND);
    }

    @Test
    void deleteShop_withProducts_returns409() {
        createProduct(shopA, "Keyboard", "19.99");

        var result = mvc.delete().with(seller("s1")).uri("/api/shops/{id}", shopA).exchange();

        assertProblem(result, HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains("products");
        assertThat(mvc.get().uri("/api/shops/{id}", shopA)).hasStatusOk();
    }

    @Test
    void createProduct_inAnotherSellersShop_returns403() {
        var result = mvc.post().with(seller("s2")).uri("/api/products").contentType(APPLICATION_JSON)
                .content(productJson(shopA, "Keyboard", "19.99")).exchange();

        assertProblem(result, HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/products?shopId={id}", shopA))
                .bodyJson().extractingPath("$.totalElements").isEqualTo(0);
    }

    @Test
    void updateProduct_ofAnotherSellersShop_returns403() {
        var id = createProduct(shopA, "Keyboard", "19.99");

        var result = mvc.put().with(seller("s2")).uri("/api/products/{id}", id).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Hijacked\",\"price\":0.01}").exchange();

        assertProblem(result, HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/products/{id}", id)).bodyJson().extractingPath("$.name")
                .isEqualTo("Keyboard");
    }

    @Test
    void deleteProduct_ofAnotherSellersShop_returns403() {
        var id = createProduct(shopA, "Keyboard", "19.99");

        var result = mvc.delete().with(seller("s2")).uri("/api/products/{id}", id).exchange();

        assertProblem(result, HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/api/products/{id}", id)).hasStatusOk();
    }

    private MvcTestResult post(String body) {
        return mvc.post().with(seller("s1")).uri("/api/products").contentType(APPLICATION_JSON).content(body).exchange();
    }

    private static String productJson(String shopId, String name, String price) {
        return "{\"shopId\":\"%s\",\"name\":\"%s\",\"price\":%s}".formatted(shopId, name, price);
    }

    private String createShop(String slug) {
        return createdId(mvc.post().with(seller("s1")).uri("/api/shops").contentType(APPLICATION_JSON)
                .content("{\"name\":\"%s\",\"slug\":\"%s\"}".formatted(slug, slug)).exchange());
    }

    private String createProduct(String shopId, String name, String price) {
        return createdId(post(productJson(shopId, name, price)));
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
