package com.marketplace.order.remote;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.TestcontainersConfiguration;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/** Level 1 and 2 of the K5 ladder: the switch turns breaker, bulkhead and retry off together. */
@SpringBootTest(properties = {
        ResilienceTests.TOKEN_URI,
        "marketplace.resilience.enabled=false",
        "resilience4j.circuitbreaker.configs.default.sliding-window-size=4",
        "resilience4j.circuitbreaker.configs.default.minimum-number-of-calls=4"})
@EnableWireMock(@ConfigureWireMock(name = "remote", baseUrlProperties = {
        "spring.http.serviceclient.inventory.base-url", "spring.http.serviceclient.payment.base-url"}))
@Import(TestcontainersConfiguration.class)
class ResilienceDisabledTests {

    @Autowired
    RemoteInventory inventory;

    @InjectWireMock("remote")
    WireMockServer server;

    @Test
    void resilienceDisabled_callsDirectly() {
        server.stubFor(post("/realms/marketplace/protocol/openid-connect/token").willReturn(
                okJson("{\"access_token\":\"t\",\"token_type\":\"Bearer\",\"expires_in\":300}")));
        server.stubFor(post("/internal/reservations").willReturn(serviceUnavailable()));

        IntStream.range(0, 5).forEach(i -> assertThat(inventory.reserve(UUID.randomUUID(),
                Map.of(UUID.randomUUID(), 1))).isEqualTo(new ReserveOutcome.Unavailable()));

        // No retries and no breaker: exactly one request per call, all five of them.
        assertThat(server.findAll(postRequestedFor(urlEqualTo("/internal/reservations")))).hasSize(5);
    }
}
