package com.marketplace.order;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One WireMock server plays the catalog service's and the cart service's internal APIs and Keycloak's token endpoint; their paths do
 * not overlap. Every stub answers the way the real catalog would.
 */
record CatalogStubs(WireMockServer server) {

    static final String TOKEN = "service-token";

    // Test properties: the catalog service group and the token endpoint point at the WireMock server.
    static final String CATALOG_URL = "spring.http.serviceclient.catalog.base-url";
    static final String CART_URL = "spring.http.serviceclient.cart.base-url";
    static final String TOKEN_URI = "spring.security.oauth2.client.provider.keycloak.token-uri="
            + "${spring.http.serviceclient.catalog.base-url}/realms/marketplace/protocol/openid-connect/token";

    record CartItem(UUID productId, int quantity) {
    }

    record Product(UUID id, String name, String price, UUID shopId, String shopName, String ownerId) {
    }

    /** The token endpoint answers; the cart and the catalog are stubbed per test. */
    CatalogStubs withToken() {
        server.stubFor(post("/realms/marketplace/protocol/openid-connect/token").willReturn(okJson(
                "{\"access_token\":\"%s\",\"token_type\":\"Bearer\",\"expires_in\":300}".formatted(TOKEN))));
        return this;
    }

    CatalogStubs cart(String buyerId, long version, CartItem... items) {
        String lines = Arrays.stream(items)
                .map(item -> "{\"productId\":\"%s\",\"quantity\":%d}".formatted(item.productId(), item.quantity()))
                .collect(Collectors.joining(","));
        server.stubFor(get("/internal/carts/" + buyerId).willReturn(okJson("{\"version\":" + version + ",\"lines\":[" + lines + "]}")));
        return this;
    }

    /** Answers every lookup with these products, whatever ids were asked for. */
    CatalogStubs products(Product... products) {
        server.stubFor(get(urlPathEqualTo("/internal/products")).atPriority(5).willReturn(productsBody(products)));
        return this;
    }

    /** Answers the lookups whose ids include {@code id}; the rest get the answer of {@link #products}. */
    CatalogStubs productsWhenAsked(UUID id, List<Product> products) {
        server.stubFor(get(urlPathEqualTo("/internal/products")).atPriority(1)
                .withQueryParam("ids", containing(id.toString()))
                .willReturn(productsBody(products.toArray(Product[]::new))));
        return this;
    }

    void cartFails(Fault fault) {
        server.stubFor(get("/internal/carts/b1").atPriority(1).willReturn(aResponse().withFault(fault)));
    }

    void productsFail(Fault fault) {
        server.stubFor(get(urlPathEqualTo("/internal/products")).atPriority(1).willReturn(aResponse().withFault(fault)));
    }

    void cartIsSlow(int millis) {
        server.stubFor(get("/internal/carts/b1").atPriority(1)
                .willReturn(okJson("{\"version\":1,\"lines\":[]}").withFixedDelay(millis)));
    }

    private static ResponseDefinitionBuilder productsBody(Product... products) {
        String json = Arrays.stream(products)
                .map(p -> ("{\"productId\":\"%s\",\"name\":\"%s\",\"price\":%s,\"shopId\":\"%s\","
                        + "\"shopName\":\"%s\",\"ownerId\":\"%s\"}")
                        .formatted(p.id(), p.name(), p.price(), p.shopId(), p.shopName(), p.ownerId()))
                .collect(Collectors.joining(","));
        return okJson("{\"products\":[" + json + "]}");
    }
}
