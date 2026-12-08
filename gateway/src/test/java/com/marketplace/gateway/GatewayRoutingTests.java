package com.marketplace.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "GATEWAY_INVENTORY_TIMEOUT=300ms",
        "resilience4j.circuitbreaker.configs.default.sliding-window-size=4",
        "resilience4j.circuitbreaker.configs.default.minimum-number-of-calls=4",
        "resilience4j.circuitbreaker.configs.default.wait-duration-in-open-state=10s"})
@EnableWireMock({
        @ConfigureWireMock(name = "monolith", baseUrlProperties = "MONOLITH_URL"),
        @ConfigureWireMock(name = "inventory", baseUrlProperties = "INVENTORY_URL")})
class GatewayRoutingTests {

    @LocalServerPort
    int port;

    @InjectWireMock("monolith")
    WireMockServer monolith;

    @InjectWireMock("inventory")
    WireMockServer inventory;

    @Autowired
    CircuitBreakerRegistry breakers;

    final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void setUp() {
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        monolith.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"monolith\"}")));
        inventory.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"inventory\"}")));
    }

    @Test
    void inventoryPaths_goToInventory() throws Exception {
        var response = send("/api/inventory/42");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("inventory");
        inventory.verify(getRequestedFor(urlEqualTo("/api/inventory/42")));
        assertThat(monolith.getAllServeEvents()).isEmpty();
    }

    @Test
    void otherApiPaths_goToMonolith() throws Exception {
        var response = send("/api/products?page=0&size=20");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("monolith");
        monolith.verify(getRequestedFor(urlEqualTo("/api/products?page=0&size=20")));
        assertThat(inventory.getAllServeEvents()).isEmpty();
    }

    @Test
    void internalPaths_return404_andReachNoBackend() throws Exception {
        for (String path : List.of("/internal/reservations", "/internal/products/x")) {
            var response = send(path);

            assertThat(response.statusCode()).isEqualTo(404);
            assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                    type -> assertThat(type).startsWith("application/problem+json"));
        }
        assertThat(monolith.getAllServeEvents()).isEmpty();
        assertThat(inventory.getAllServeEvents()).isEmpty();
    }

    @Test
    void pathTraversalToInternal_isNotForwarded() throws Exception {
        for (String path : List.of("/api/../internal/products/x", "/api/%2e%2e/internal/products/x",
                "/api/%2E%2E/internal/products/x", "/api/inventory/..%2F..%2Finternal/reservations")) {
            var response = send(path);

            assertThat(response.statusCode()).as(path).isBetween(400, 499);
        }
        assertThat(received(monolith)).noneMatch(url -> url.toLowerCase().contains("internal"));
        assertThat(received(inventory)).noneMatch(url -> url.toLowerCase().contains("internal"));
    }

    @Test
    void authorizationHeader_isForwarded() throws Exception {
        send("/api/orders", "Bearer abc");
        send("/api/inventory/1", "Bearer xyz");

        monolith.verify(getRequestedFor(urlEqualTo("/api/orders")).withHeader("Authorization", equalTo("Bearer abc")));
        inventory.verify(getRequestedFor(urlEqualTo("/api/inventory/1"))
                .withHeader("Authorization", equalTo("Bearer xyz")));
    }

    @Test
    void slowInventory_withBreaker_returns503ProblemQuickly() throws Exception {
        inventory.stubFor(get(urlMatching("/api/inventory/.*"))
                .willReturn(okJson("{}").withFixedDelay(1000)));
        for (int i = 0; i < 4; i++) {
            assertThat(send("/api/inventory/1").statusCode()).isEqualTo(503);
        }

        long started = System.nanoTime();
        var response = send("/api/inventory/1");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("Inventory is not responding, try again later");
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(elapsedMillis).isLessThan(100);
        assertThat(inventory.findAll(anyRequestedFor(anyUrl()))).hasSize(4);
    }

    @Test
    void apiDocs_ofBothServices_areServed() throws Exception {
        monolith.stubFor(get("/v3/api-docs").willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"m\"}}")));
        inventory.stubFor(get("/v3/api-docs").willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"i\"}}")));

        var fromMonolith = send("/v3/api-docs/monolith");
        var fromInventory = send("/v3/api-docs/inventory");

        assertThat(fromMonolith.statusCode()).isEqualTo(200);
        assertThat(fromMonolith.body()).contains("\"m\"");
        assertThat(fromInventory.statusCode()).isEqualTo(200);
        assertThat(fromInventory.body()).contains("\"i\"");
    }

    // Worst case for one shop with inventory hanging and the breaker still closed: reserve tried three
    // times at 2 s, then release three times at 2 s. The gateway must wait that out, not answer 504
    // while the order is still being settled behind it.
    @Test
    void slowCheckout_withinTheMonolithsOwnBudget_isNotCutOff() throws Exception {
        monolith.stubFor(post("/api/checkout").willReturn(okJson("{\"orders\":[]}").withFixedDelay(13_000)));

        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/checkout"))
                .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(40)).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> send(String path) throws IOException, InterruptedException {
        return send(path, null);
    }

    private HttpResponse<String> send(String path, String authorization) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(5));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static List<String> received(WireMockServer server) {
        return server.findAll(anyRequestedFor(anyUrl())).stream().map(LoggedRequest::getUrl).toList();
    }
}
