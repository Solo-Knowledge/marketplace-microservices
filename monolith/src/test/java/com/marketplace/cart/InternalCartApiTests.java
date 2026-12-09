package com.marketplace.cart;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static com.marketplace.TestUsers.service;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.marketplace.TestcontainersConfiguration;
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

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InternalCartApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    String first;
    String second;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE products, shops, cart_items");
        String shopId = createdId(mvc.post().uri("/api/shops").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Shop\",\"slug\":\"internal-cart-shop\"}").exchange());
        first = createProduct(shopId, "First");
        second = createProduct(shopId, "Second");
    }

    @Test
    void cart_asService_returnsLinesInOrderAdded() {
        putItem("b1", second, 1);
        putItem("b1", first, 4);

        var result = cart(service(), "b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.lines.length()").isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.lines[0].productId").isEqualTo(second);
        assertThat(result).bodyJson().extractingPath("$.lines[0].quantity").isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.lines[1].productId").isEqualTo(first);
        assertThat(result).bodyJson().extractingPath("$.lines[1].quantity").isEqualTo(4);
    }

    @Test
    void emptyCart_returnsNoLines() {
        var result = cart(service(), "nobody");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.lines.length()").isEqualTo(0);
    }

    @Test
    void internalCart_rejectsUserTokens() {
        assertThat(cart(buyer("b1"), "b1")).hasStatus(HttpStatus.FORBIDDEN)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(cart(seller("s1"), "b1")).hasStatus(HttpStatus.FORBIDDEN)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    private MvcTestResult cart(org.springframework.test.web.servlet.request.RequestPostProcessor caller,
            String buyerId) {
        return mvc.get().uri("/internal/carts/{buyerId}", buyerId).with(caller).exchange();
    }

    private void putItem(String buyerId, String productId, int quantity) {
        assertThat(mvc.put().uri("/api/cart/items/{id}", productId).with(buyer(buyerId))
                .contentType(APPLICATION_JSON).content("{\"quantity\":" + quantity + "}").exchange()).hasStatusOk();
    }

    private String createProduct(String shopId, String name) {
        return createdId(mvc.post().uri("/api/products").with(seller("s1")).contentType(APPLICATION_JSON)
                .content("{\"shopId\":\"%s\",\"name\":\"%s\",\"price\":2.50}".formatted(shopId, name)).exchange());
    }

    private static String createdId(MvcTestResult result) {
        assertThat(result).hasStatus(HttpStatus.CREATED);
        var location = result.getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }
}
