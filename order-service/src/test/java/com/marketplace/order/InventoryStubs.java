package com.marketplace.order;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import java.util.UUID;

/**
 * Plays inventory's internal flash sale API on the same WireMock server as {@link MonolithStubs} (the paths do
 * not overlap). Every stub answers the way the real inventory service would.
 */
record InventoryStubs(WireMockServer server) {

    // Test property: the inventory group points at the WireMock server.
    static final String INVENTORY_URL = "spring.http.serviceclient.inventory.base-url";

    private static final String PROBLEM_JSON = "application/problem+json";

    /** The buyer got a slot: the sale's terms come back. */
    InventoryStubs claimed(UUID saleId, UUID productId, String price) {
        server.stubFor(claim(saleId).willReturn(okJson(terms(saleId, productId, price))));
        return this;
    }

    /** Inventory refuses the claim with 409 and this {@code code}. */
    InventoryStubs refused(UUID saleId, String code) {
        server.stubFor(claim(saleId).willReturn(aResponse().withStatus(409)
                .withHeader("Content-Type", PROBLEM_JSON)
                .withBody(("{\"type\":\"about:blank\",\"title\":\"Conflict\",\"status\":409,"
                        + "\"detail\":\"Flash sale %s refused: %s\",\"code\":\"%s\"}").formatted(saleId, code, code))));
        return this;
    }

    InventoryStubs unknown(UUID saleId) {
        server.stubFor(claim(saleId).willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", PROBLEM_JSON)
                .withBody("{\"type\":\"about:blank\",\"title\":\"Not Found\",\"status\":404,"
                        + "\"detail\":\"Flash sale " + saleId + " not found\"}")));
        return this;
    }

    InventoryStubs fails(UUID saleId) {
        server.stubFor(claim(saleId).willReturn(aResponse().withStatus(500)));
        return this;
    }

    InventoryStubs down(UUID saleId) {
        server.stubFor(claim(saleId).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        return this;
    }

    /** The first claim gets a 500, the next ones the sale's terms. */
    InventoryStubs failsOnceThenClaimed(UUID saleId, UUID productId, String price) {
        String scenario = "fails-once-" + saleId;
        server.stubFor(claim(saleId).inScenario(scenario).whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500)).willSetStateTo("failed"));
        server.stubFor(claim(saleId).inScenario(scenario).whenScenarioStateIs("failed")
                .willReturn(okJson(terms(saleId, productId, price))));
        return this;
    }

    /** Inventory takes the slot back: 204, whatever there was to undo. */
    InventoryStubs releases(UUID saleId) {
        server.stubFor(delete(urlPathMatching(path(saleId) + "/[^/]+")).willReturn(aResponse().withStatus(204)));
        return this;
    }

    InventoryStubs releaseFails(UUID saleId) {
        server.stubFor(delete(urlPathMatching(path(saleId) + "/[^/]+")).willReturn(aResponse().withStatus(500)));
        return this;
    }

    int releaseRequests(UUID saleId, String buyerId) {
        return server.countRequestsMatching(deleteRequestedFor(urlPathEqualTo(path(saleId) + "/" + buyerId)).build())
                .getCount();
    }

    int claimRequests(UUID saleId) {
        return server.countRequestsMatching(postRequestedFor(urlPathEqualTo(path(saleId))).build()).getCount();
    }

    private static MappingBuilder claim(UUID saleId) {
        return post(urlPathEqualTo(path(saleId)));
    }

    private static String path(UUID saleId) {
        return "/internal/flash-sales/" + saleId + "/claims";
    }

    private static String terms(UUID saleId, UUID productId, String price) {
        return "{\"flashSaleId\":\"%s\",\"productId\":\"%s\",\"price\":%s}".formatted(saleId, productId, price);
    }
}
