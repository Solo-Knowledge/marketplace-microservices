package com.marketplace.catalog;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static com.marketplace.TestUsers.service;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.marketplace.TestcontainersConfiguration;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InternalProductApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    String shopId;
    String productId;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE products, shops");
        shopId = createdId(mvc.post().uri("/api/shops").with(seller("seller-1")).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Shop\",\"slug\":\"internal-shop\"}").exchange());
        productId = createdId(mvc.post().uri("/api/products").with(seller("seller-1")).contentType(APPLICATION_JSON)
                .content("{\"shopId\":\"%s\",\"name\":\"P\",\"price\":1.00}".formatted(shopId)).exchange());
    }

    @Test
    void product_asService_returnsShopAndOwner() {
        var result = product(service(), productId);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.productId").isEqualTo(productId);
        assertThat(result).bodyJson().extractingPath("$.shopId").isEqualTo(shopId);
        assertThat(result).bodyJson().extractingPath("$.ownerId").isEqualTo("seller-1");
    }

    @Test
    void products_asService_returnsNamePriceShopNameAndOwner_skippingUnknownIds() {
        var result = products(service(), productId + "," + UUID.randomUUID());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.products.length()").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.products[0].productId").isEqualTo(productId);
        assertThat(result).bodyJson().extractingPath("$.products[0].name").isEqualTo("P");
        assertThat(result).bodyJson().extractingPath("$.products[0].price").isEqualTo(1.0);
        assertThat(result).bodyJson().extractingPath("$.products[0].shopId").isEqualTo(shopId);
        assertThat(result).bodyJson().extractingPath("$.products[0].shopName").isEqualTo("Shop");
        assertThat(result).bodyJson().extractingPath("$.products[0].ownerId").isEqualTo("seller-1");
    }

    @Test
    void products_moreThan100Ids_returns400() {
        String ids = IntStream.range(0, 101).mapToObj(i -> UUID.randomUUID().toString())
                .collect(Collectors.joining(","));

        assertThat(products(service(), ids)).hasStatus(HttpStatus.BAD_REQUEST)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(products(service(), "")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void products_rejectUserTokens() {
        assertThat(products(buyer("b1"), productId)).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void unknownProduct_returns404() {
        var result = product(service(), UUID.randomUUID().toString());

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    @Test
    void internalEndpoints_rejectUserTokens() {
        assertThat(product(buyer("b1"), productId)).hasStatus(HttpStatus.FORBIDDEN)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(product(seller("seller-1"), productId)).hasStatus(HttpStatus.FORBIDDEN)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    private MvcTestResult product(RequestPostProcessor caller, String id) {
        return mvc.get().uri("/internal/products/{id}", id).with(caller).exchange();
    }

    private MvcTestResult products(RequestPostProcessor caller, String ids) {
        return mvc.get().uri("/internal/products?ids={ids}", ids).with(caller).exchange();
    }

    private static String createdId(MvcTestResult result) {
        assertThat(result).hasStatus(HttpStatus.CREATED);
        var location = result.getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }
}
