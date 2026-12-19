package com.marketplace.cart;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import java.util.Arrays;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One WireMock server plays the catalog's internal API and Keycloak's token endpoint; their paths do not
 * overlap. The catalog answers every lookup with the products it was given, whatever ids were asked for.
 */
record CatalogStubs(WireMockServer server) {

    static final String TOKEN = "service-token";

    // Test properties: the catalog and the token endpoint point at the WireMock server.
    static final String CATALOG_URL = "marketplace.catalog.url";
    static final String TOKEN_URI = "spring.security.oauth2.client.provider.keycloak.token-uri="
            + "${marketplace.catalog.url}/realms/marketplace/protocol/openid-connect/token";

    record Product(UUID id, String name, String price, UUID shopId) {
    }

    CatalogStubs withToken() {
        server.stubFor(post("/realms/marketplace/protocol/openid-connect/token").willReturn(okJson(
                "{\"access_token\":\"%s\",\"token_type\":\"Bearer\",\"expires_in\":300}".formatted(TOKEN))));
        return this;
    }

    /** Keycloak accepts the connection and then answers after 8 s, far past the token client's read timeout. */
    CatalogStubs tokenEndpointHangs() {
        server.stubFor(post("/realms/marketplace/protocol/openid-connect/token").atPriority(1)
                .willReturn(okJson("{\"access_token\":\"%s\",\"token_type\":\"Bearer\",\"expires_in\":300}"
                        .formatted(TOKEN)).withFixedDelay(8_000)));
        return this;
    }

    CatalogStubs products(Product... products) {
        server.stubFor(get(urlPathEqualTo("/internal/products")).atPriority(5).willReturn(okJson(body(products))));
        return this;
    }

    void catalogBodyCutShort() {
        server.stubFor(get(urlPathEqualTo("/internal/products")).atPriority(1)
                .willReturn(aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK)));
    }

    void catalogDown() {
        server.stubFor(get(urlPathEqualTo("/internal/products")).atPriority(1)
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    }

    private static String body(Product... products) {
        String json = Arrays.stream(products)
                .map(p -> ("{\"productId\":\"%s\",\"name\":\"%s\",\"price\":%s,\"shopId\":\"%s\","
                        + "\"shopName\":\"Shop\",\"ownerId\":\"seller\"}")
                        .formatted(p.id(), p.name(), p.price(), p.shopId()))
                .collect(Collectors.joining(","));
        return "{\"products\":[" + json + "]}";
    }
}
