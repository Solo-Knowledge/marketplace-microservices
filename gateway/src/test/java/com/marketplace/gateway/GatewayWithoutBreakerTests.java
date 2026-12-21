package com.marketplace.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/** Levels 1 and 2 of the K5 ladder: no breaker on any route, only its timeout. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "GATEWAY_INVENTORY_TIMEOUT=300ms", "GATEWAY_ORDER_TIMEOUT=300ms", "GATEWAY_ORDER_QUERY_TIMEOUT=300ms", "GATEWAY_BREAKER_ENABLED=false"})
@EnableWireMock({
        @ConfigureWireMock(name = "catalog", baseUrlProperties = "CATALOG_URL",
                configurationCustomizers = GatewayRoutingTests.Http1Only.class),
        @ConfigureWireMock(name = "inventory", baseUrlProperties = "INVENTORY_URL"),
        @ConfigureWireMock(name = "order", baseUrlProperties = "ORDER_URL"),
        @ConfigureWireMock(name = "orderQuery", baseUrlProperties = "ORDER_QUERY_URL")})
class GatewayWithoutBreakerTests {

    @LocalServerPort
    int port;

    @InjectWireMock("catalog")
    WireMockServer catalog;

    @InjectWireMock("inventory")
    WireMockServer inventory;

    @InjectWireMock("orderQuery")
    WireMockServer orderQuery;

    @Test
    void slowOrderService_withoutBreaker_returns504AfterTimeout() throws Exception {
        orderQuery.stubFor(get(urlMatching("/api/orders/.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        long started = System.nanoTime();
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders/1"))
                .build(), HttpResponse.BodyHandlers.ofString());
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(elapsedMillis).isBetween(300L, 900L);
    }

    @Test
    void slowInventory_withoutBreaker_returns504AfterTimeout() throws Exception {
        inventory.stubFor(get(urlMatching("/api/inventory/.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        long started = System.nanoTime();
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/inventory/1"))
                .build(), HttpResponse.BodyHandlers.ofString());
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(elapsedMillis).isBetween(300L, 900L);
    }

    @Test
    void catalogUnreachable_withoutBreaker_returns502Problem() throws Exception {
        catalog.stubFor(get(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/products"))
                .build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
    }
}
