package com.marketplace.notification;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;

/** One WireMock server plays Keycloak: the token endpoint and the admin API's user lookup. */
record KeycloakStubs(WireMockServer server) {

    static final String KEYCLOAK_URL = "spring.http.serviceclient.keycloak.base-url";
    static final String TOKEN_URI = "spring.security.oauth2.client.provider.keycloak.token-uri="
            + "${spring.http.serviceclient.keycloak.base-url}/realms/marketplace/protocol/openid-connect/token";

    static String userPath(String id) {
        return "/admin/realms/marketplace/users/" + id;
    }

    KeycloakStubs withToken() {
        server.stubFor(post("/realms/marketplace/protocol/openid-connect/token").willReturn(okJson(
                "{\"access_token\":\"service-token\",\"token_type\":\"Bearer\",\"expires_in\":300}")));
        return this;
    }

    KeycloakStubs user(String id, String email) {
        server.stubFor(get(userPath(id)).willReturn(okJson(
                "{\"id\":\"%s\",\"username\":\"%s\",\"email\":\"%s\"}".formatted(id, id, email))));
        return this;
    }

    KeycloakStubs userWithoutEmail(String id) {
        server.stubFor(get(userPath(id)).willReturn(okJson("{\"id\":\"%s\",\"username\":\"%s\"}".formatted(id, id))));
        return this;
    }

    KeycloakStubs unknownUser(String id) {
        server.stubFor(get(userPath(id)).willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/json").withBody("{\"error\":\"User not found\"}")));
        return this;
    }

    /** The first lookup fails with {@code status}; later ones get the user. */
    KeycloakStubs userAfterFailure(String id, String email, int status) {
        server.stubFor(get(userPath(id)).inScenario("flaky-" + id).whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(status)).willSetStateTo("recovered"));
        server.stubFor(get(userPath(id)).inScenario("flaky-" + id).whenScenarioStateIs("recovered")
                .willReturn(okJson("{\"id\":\"%s\",\"email\":\"%s\"}".formatted(id, email))));
        return this;
    }
}
