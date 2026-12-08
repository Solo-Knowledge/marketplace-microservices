package com.marketplace.order;

import static com.marketplace.TestUsers.buyer;
import static com.marketplace.TestUsers.seller;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.MediaType.APPLICATION_JSON;

import com.jayway.jsonpath.JsonPath;
import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Sets up shops, stock and carts through the public API. */
record Shopping(MockMvcTester mvc, JdbcTemplate jdbcTemplate) {

    void clean() {
        jdbcTemplate.execute("TRUNCATE products, shops, stock_items, reservations, payments, cart_items, "
                + "orders, order_lines");
    }

    String shop(String sellerId) {
        var slug = "shop-" + UUID.randomUUID().toString().substring(0, 8);
        return createdId(mvc.post().uri("/api/shops").with(seller(sellerId)).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Shop\",\"slug\":\"%s\"}".formatted(slug)).exchange());
    }

    String product(String sellerId, String shopId, String price, int stock) {
        var productId = createdId(mvc.post().uri("/api/products").with(seller(sellerId))
                .contentType(APPLICATION_JSON)
                .content("{\"shopId\":\"%s\",\"name\":\"Product\",\"price\":%s}".formatted(shopId, price))
                .exchange());
        // The stock item appears once the ProductCreated event has been handled.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(
                mvc.put().uri("/api/inventory/{id}", productId).with(seller(sellerId))
                        .contentType(APPLICATION_JSON).content("{\"available\":%d}".formatted(stock)))
                .hasStatusOk());
        return productId;
    }

    void addToCart(String buyerId, String productId, int quantity) {
        assertThat(mvc.put().uri("/api/cart/items/{id}", productId).with(buyer(buyerId))
                .contentType(APPLICATION_JSON).content("{\"quantity\":%d}".formatted(quantity)))
                .hasStatusOk();
    }

    MvcTestResult checkout(String buyerId) {
        return mvc.post().uri("/api/checkout").with(buyer(buyerId)).exchange();
    }

    int available(String productId) {
        return stockColumn("available", productId);
    }

    int reserved(String productId) {
        return stockColumn("reserved", productId);
    }

    int orderCount() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM orders", Integer.class);
    }

    static <T> T read(MvcTestResult result, String path) {
        try {
            return JsonPath.read(result.getResponse().getContentAsString(), path);
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private int stockColumn(String column, String productId) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM stock_items WHERE product_id = ?::uuid",
                Integer.class, productId);
    }

    private static String createdId(MvcTestResult result) {
        assertThat(result).hasStatus(HttpStatus.CREATED);
        var location = result.getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }
}
