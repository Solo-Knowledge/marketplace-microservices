package com.marketplace.order;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.noContent;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import java.util.UUID;

/**
 * One WireMock server plays the inventory service, the payment service and Keycloak's token
 * endpoint; their paths do not overlap. Every stub here answers the way the real service would.
 */
record RemoteStubs(WireMockServer server) {

    static final String TOKEN = "service-token";

    // Test properties: both service groups and the token endpoint point at the WireMock server.
    static final String TOKEN_URI = "spring.security.oauth2.client.provider.keycloak.token-uri="
            + "${spring.http.serviceclient.inventory.base-url}/realms/marketplace/protocol/openid-connect/token";
    static final String INVENTORY_URL = "spring.http.serviceclient.inventory.base-url";
    static final String PAYMENT_URL = "spring.http.serviceclient.payment.base-url";

    /** Stock is there, payment goes through, commit and release succeed. */
    RemoteStubs happyPath() {
        server.stubFor(post("/realms/marketplace/protocol/openid-connect/token").willReturn(okJson(
                "{\"access_token\":\"%s\",\"token_type\":\"Bearer\",\"expires_in\":300}".formatted(TOKEN))));
        server.stubFor(post("/internal/reservations").atPriority(10)
                .willReturn(okJson("{\"status\":\"RESERVED\"}")));
        server.stubFor(post(urlPathMatching("/internal/reservations/[^/]+/(commit|release)")).willReturn(noContent()));
        chargeAnswers(okJson("{\"paymentId\":\"%s\",\"status\":\"SUCCEEDED\"}".formatted(UUID.randomUUID())));
        return this;
    }

    void outOfStock(String productId) {
        server.stubFor(post("/internal/reservations").atPriority(1)
                .withRequestBody(matchingJsonPath("$.lines[?(@.productId == '%s')]".formatted(productId)))
                .willReturn(okJson("{\"status\":\"INSUFFICIENT\",\"shortOf\":[\"%s\"]}".formatted(productId))));
    }

    void reserveAnswers(ResponseDefinitionBuilder response) {
        server.stubFor(post("/internal/reservations").atPriority(1).willReturn(response));
    }

    void reserveContended() {
        reserveAnswers(aResponse().withStatus(409).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"status\":409,\"detail\":\"Stock is changing too fast, try again\"}"));
    }

    void inventoryDown() {
        reserveAnswers(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));
    }

    void chargeAnswers(ResponseDefinitionBuilder response) {
        server.stubFor(post("/internal/payments").willReturn(response));
    }

    void chargeDeclined() {
        chargeAnswers(okJson(("{\"paymentId\":\"%s\",\"status\":\"DECLINED\","
                + "\"declineReason\":\"Amount exceeds fake card limit\"}").formatted(UUID.randomUUID())));
    }

    void chargeFails() {
        chargeAnswers(serverError());
    }

    int reserveCalls() {
        return count(postRequestedFor(urlEqualTo("/internal/reservations")));
    }

    int chargeCalls() {
        return count(postRequestedFor(urlEqualTo("/internal/payments")));
    }

    int commitCalls() {
        return count(postRequestedFor(urlPathMatching("/internal/reservations/[^/]+/commit")));
    }

    int releaseCalls() {
        return count(postRequestedFor(urlPathMatching("/internal/reservations/[^/]+/release")));
    }

    private int count(RequestPatternBuilder pattern) {
        return server.findAll(pattern).size();
    }
}
