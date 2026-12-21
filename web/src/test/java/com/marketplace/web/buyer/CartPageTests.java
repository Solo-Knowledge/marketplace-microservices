package com.marketplace.web.buyer;

import static com.marketplace.web.ApiJson.pageJson;
import static com.marketplace.web.ApiJson.problemJson;
import static com.marketplace.web.ApiJson.shopJson;
import static com.marketplace.web.MockApiServer.API;
import static com.marketplace.web.WebTestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.marketplace.web.MockApiServer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@MockApiServer
class CartPageTests {

    static final UUID SHOP_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID SHOP_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MockRestServiceServer api;

    @Test
    void addToCart_addsToExistingQuantity() {
        api.expect(requestTo(API + "/api/cart")).andExpect(method(GET))
                .andRespond(withSuccess(cartJson(itemJson(P1, "Ấm trà", "10.00", 2, true)), APPLICATION_JSON));
        api.expect(requestTo(API + "/api/cart/items/" + P1)).andExpect(method(PUT))
                .andExpect(content().json("{\"quantity\":3}"))
                .andRespond(withSuccess(cartJson(itemJson(P1, "Ấm trà", "10.00", 3, true)), APPLICATION_JSON));

        var result = mvc.post().uri("/cart/items/{id}", P1).param("quantity", "1").header("HX-Request", "true")
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đã thêm vào giỏ");
        api.verify();
    }

    @Test
    void cartPage_marksUnavailableItems() {
        api.expect(requestTo(API + "/api/cart"))
                .andRespond(withSuccess(cartJson(itemJson(P1, "Ấm trà", "10.00", 1, true),
                        """
                        {"productId":"%s","shopId":null,"name":null,"unitPrice":null,"quantity":2,"lineTotal":null,"available":false}"""
                                .formatted(P2)), APPLICATION_JSON));

        var result = mvc.get().uri("/cart").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Ấm trà", "Sản phẩm không còn bán");
    }

    @Test
    void cart_detailsUnavailable_showsQuantitiesAndMessage() {
        api.expect(requestTo(API + "/api/cart"))
                .andRespond(withSuccess("""
                        {"version":4,"items":[{"productId":"%s","shopId":null,"name":null,"unitPrice":null,"quantity":3,"lineTotal":null,"available":true}],"total":null,"detailsUnavailable":true}"""
                        .formatted(P1), APPLICATION_JSON));

        var result = mvc.get().uri("/cart").with(buyer("b1")).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Không tải được thông tin sản phẩm, thử lại sau.",
                P1.toString().substring(0, 8), "—", "Thanh toán");
        assertThat(result).bodyText().contains("value=\"3\"");
    }

    @Test
    void changeQuantity_returnsUpdatedCartFragment() {
        api.expect(requestTo(API + "/api/cart/items/" + P1)).andExpect(method(PUT))
                .andExpect(content().json("{\"quantity\":4}"))
                .andRespond(withSuccess(cartWithTotal("40.00", itemJson(P1, "Ấm trà", "10.00", 4, true)),
                        APPLICATION_JSON));

        var result = mvc.put().uri("/cart/items/{id}", P1).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("quantity=4").header("HX-Request", "true").with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("40.00").doesNotContain("<html");
        api.verify();
    }

    @Test
    void removeItem_callsApiDelete() {
        api.expect(requestTo(API + "/api/cart/items/" + P1)).andExpect(method(DELETE)).andRespond(withNoContent());
        api.expect(requestTo(API + "/api/cart")).andExpect(method(GET))
                .andRespond(withSuccess(cartWithTotal("0.00"), APPLICATION_JSON));

        var result = mvc.delete().uri("/cart/items/{id}", P1).header("HX-Request", "true")
                .with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        api.verify();
    }

    @Test
    void checkout_showsEachOrderWithStatusAndReason() {
        api.expect(requestTo(API + "/api/checkout")).andExpect(method(POST))
                .andRespond(withSuccess("""
                        {"checkoutId":"%s","orders":[
                          {"orderId":"%s","shopId":"%s","status":"PAID","cancelReason":null,"total":19.99},
                          {"orderId":"%s","shopId":"%s","status":"CANCELLED","cancelReason":"OUT_OF_STOCK","total":20000.00}]}"""
                        .formatted(UUID.randomUUID(), UUID.randomUUID(), SHOP_A, UUID.randomUUID(), SHOP_B),
                        APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A"), shopJson(SHOP_B, "Shop B")),
                        APPLICATION_JSON));

        var result = mvc.post().uri("/checkout").with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Shop A", "Shop B", "Đã thanh toán", "Đã huỷ", "Hết hàng")
                .doesNotContain("hx-trigger=\"every 3s\"");
        api.verify();
    }

    /** From phase 4 checkout answers before orders settle; the result page keeps their status live (spec 5.8). */
    @Test
    void checkout_pendingOrder_pollsItsStatus() {
        UUID pending = UUID.randomUUID();
        api.expect(requestTo(API + "/api/checkout")).andExpect(method(POST))
                .andRespond(withSuccess("""
                        {"checkoutId":"%s","orders":[
                          {"orderId":"%s","shopId":"%s","status":"PENDING","cancelReason":null,"total":19.99}]}"""
                        .formatted(UUID.randomUUID(), pending, SHOP_A), APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));

        var result = mvc.post().uri("/checkout").with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Đang giữ hàng", "hx-get=\"/orders/" + pending + "/status?seen=PENDING:\"",
                "hx-trigger=\"every 3s\"", "/orders/" + pending + "?placed=1");
    }

    @Test
    void checkout_reservedOrder_rendersWithoutPaymentDetails() {
        api.expect(requestTo(API + "/api/checkout")).andExpect(method(POST))
                .andRespond(withSuccess("""
                        {"checkoutId":"%s","orders":[
                          {"orderId":"%s","shopId":"%s","status":"RESERVED","cancelReason":null,"total":19.99}]}"""
                        .formatted(UUID.randomUUID(), UUID.randomUUID(), SHOP_A), APPLICATION_JSON));
        api.expect(requestTo(startsWith(API + "/api/shops")))
                .andRespond(withSuccess(pageJson(shopJson(SHOP_A, "Shop A")), APPLICATION_JSON));

        var result = mvc.post().uri("/checkout").with(buyer("b1")).with(csrf()).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyText().contains("Chờ thanh toán", ">Thanh toán</button>");
    }

    @Test
    void checkout_whenApiRejects_showsAlertAndKeepsCart() {
        String detail = "Product " + P2 + " is no longer available";
        api.expect(requestTo(API + "/api/checkout")).andExpect(method(POST))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(APPLICATION_PROBLEM_JSON)
                        .body(problemJson(422, detail)));

        var result = mvc.post().uri("/checkout").header("HX-Request", "true").with(buyer("b1")).with(csrf())
                .exchange();

        assertThat(result).hasStatusOk().hasHeader("HX-Retarget", "#alerts").hasHeader("HX-Reselect", "unset");
        assertThat(result).bodyText().contains(detail);
        api.verify();
    }

    static String cartJson(String... items) {
        return cartWithTotal("10.00", items);
    }

    static String cartWithTotal(String total, String... items) {
        return "{\"version\":1,\"items\":[%s],\"total\":%s,\"detailsUnavailable\":false}".formatted(String.join(",", items), total);
    }

    static String itemJson(UUID productId, String name, String price, int quantity, boolean available) {
        return """
                {"productId":"%s","shopId":"%s","name":"%s","unitPrice":%s,"quantity":%d,"lineTotal":%s,"available":%s}"""
                .formatted(productId, SHOP_A, name, price, quantity,
                        new java.math.BigDecimal(price).multiply(java.math.BigDecimal.valueOf(quantity)), available);
    }
}
