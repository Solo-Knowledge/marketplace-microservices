package com.marketplace.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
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
import org.wiremock.spring.WireMockConfigurationCustomizer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "GATEWAY_INVENTORY_TIMEOUT=300ms", "GATEWAY_ORDER_TIMEOUT=300ms", "GATEWAY_CATALOG_TIMEOUT=300ms",
        "GATEWAY_CART_TIMEOUT=300ms", "GATEWAY_ORDER_QUERY_TIMEOUT=300ms",
        "resilience4j.circuitbreaker.configs.default.sliding-window-size=4",
        "resilience4j.circuitbreaker.configs.default.minimum-number-of-calls=4",
        "resilience4j.circuitbreaker.configs.default.wait-duration-in-open-state=10s"})
@EnableWireMock({
        @ConfigureWireMock(name = "catalog", baseUrlProperties = "CATALOG_URL",
                configurationCustomizers = GatewayRoutingTests.Http1Only.class),
        @ConfigureWireMock(name = "inventory", baseUrlProperties = "INVENTORY_URL"),
        @ConfigureWireMock(name = "order", baseUrlProperties = "ORDER_URL"),
        @ConfigureWireMock(name = "cart", baseUrlProperties = "CART_URL"),
        @ConfigureWireMock(name = "orderQuery", baseUrlProperties = "ORDER_QUERY_URL")})
class GatewayRoutingTests {

    static final String ID = "7f3c1c1e-0000-4000-8000-000000000001";

    @LocalServerPort
    int port;

    @InjectWireMock("catalog")
    WireMockServer catalog;

    @InjectWireMock("inventory")
    WireMockServer inventory;

    @InjectWireMock("order")
    WireMockServer order;

    @InjectWireMock("cart")
    WireMockServer cart;

    @InjectWireMock("orderQuery")
    WireMockServer orderQuery;

    @Autowired
    CircuitBreakerRegistry breakers;

    // The catalog speaks plain HTTP/1.1. The default client would upgrade to WireMock's h2c, where a connection
    // reset cannot be injected: WireMock answers 500 itself.
    public static class Http1Only implements WireMockConfigurationCustomizer {

        @Override
        public void customize(WireMockConfiguration configuration, ConfigureWireMock options) {
            configuration.http2PlainDisabled(true);
        }
    }

    final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void setUp() {
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        catalog.resetAll();
        catalog.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"catalog\"}")));
        inventory.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"inventory\"}")));
        order.resetAll();
        order.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"order\"}")));
        order.stubFor(post(anyUrl()).willReturn(okJson("{\"from\":\"order\"}")));
        orderQuery.resetAll();
        orderQuery.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"order-query\"}")));
        cart.resetAll();
        cart.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"cart\"}")));
        cart.stubFor(put(anyUrl()).willReturn(okJson("{\"from\":\"cart\"}")));
    }

    @Test
    void inventoryPaths_goToInventory() throws Exception {
        var response = send("/api/inventory/42");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("inventory");
        inventory.verify(getRequestedFor(urlEqualTo("/api/inventory/42")));
        assertThat(catalog.getAllServeEvents()).isEmpty();
    }

    @Test
    void catalogPaths_goToCatalog() throws Exception {
        for (String path : List.of("/api/products?page=0&size=20", "/api/products/" + ID, "/api/shops",
                "/api/shops/" + ID, "/api/seller/shops?page=0")) {
            var response = send(path);

            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.body()).as(path).contains("catalog");
            catalog.verify(getRequestedFor(urlEqualTo(path)));
        }
        assertThat(order.getAllServeEvents()).isEmpty();
    }

    @Test
    void unknownApiPaths_return404_andReachNoBackend() throws Exception {
        for (String path : List.of("/api/nope", "/api/productsx", "/api/seller/shops/" + ID,
                "/api/flash-sales/" + ID)) {
            var response = send(path);

            assertThat(response.statusCode()).as(path).isEqualTo(404);
            assertThat(response.headers().firstValue("Content-Type")).as(path).hasValueSatisfying(
                    type -> assertThat(type).startsWith("application/problem+json"));
        }
        for (var backend : List.of(catalog, inventory, order, cart, orderQuery)) {
            assertThat(received(backend)).isEmpty();
        }
    }

    @Test
    void catalogUnreachable_returns503Problem() throws Exception {
        catalog.stubFor(get(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        var response = send("/api/products");

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("The catalog is not responding, try again later");
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
    }

    @Test
    void catalogTimeouts_openTheBreaker_thenFallback503IsFast() throws Exception {
        catalog.stubFor(get(urlMatching("/api/products.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        for (int i = 0; i < 4; i++) {
            assertThat(send("/api/products").statusCode()).isEqualTo(503);
        }

        long started = System.nanoTime();
        var response = send("/api/products");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("The catalog is not responding, try again later");
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(elapsedMillis).isLessThan(100);
        assertThat(catalog.findAll(anyRequestedFor(anyUrl()))).hasSize(4);
    }

    @Test
    void cartTimeouts_openTheBreaker_thenFallback503IsFast() throws Exception {
        cart.stubFor(get(urlMatching("/api/cart.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        for (int i = 0; i < 4; i++) {
            assertThat(send("/api/cart").statusCode()).isEqualTo(503);
        }

        long started = System.nanoTime();
        var response = send("/api/cart");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("The cart is not responding, try again later");
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(elapsedMillis).isLessThan(100);
        assertThat(cart.findAll(anyRequestedFor(anyUrl()))).hasSize(4);
    }

    // The cart service answers 503 itself when the catalog is down. That is not the cart being down.
    @Test
    void cart503s_doNotOpenTheBreaker() throws Exception {
        cart.stubFor(put(anyUrl()).willReturn(aResponse().withStatus(503).withBody("{}")));
        for (int i = 0; i < 10; i++) {
            assertThat(putCartItem().statusCode()).isEqualTo(503);
        }

        var response = send("/api/cart");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("cart");
        assertThat(breakers.circuitBreaker("cart").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void catalogBreakerOpen_cartStillAnswers() throws Exception {
        catalog.stubFor(get(urlMatching("/api/products.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        for (int i = 0; i < 4; i++) {
            send("/api/products");
        }
        assertThat(breakers.circuitBreaker("catalog").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        var response = send("/api/cart");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("cart");
        assertThat(breakers.circuitBreaker("cart").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void cartBreakerOpen_catalogStillAnswers() throws Exception {
        cart.stubFor(get(urlMatching("/api/cart.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        for (int i = 0; i < 4; i++) {
            send("/api/cart");
        }
        assertThat(breakers.circuitBreaker("cart").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        var response = send("/api/products");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("catalog");
        assertThat(breakers.circuitBreaker("catalog").getState())
                .isEqualTo(CircuitBreaker.State.CLOSED);
    }

    // A product that does not exist is an answer, not a failure.
    @Test
    void catalog404s_doNotOpenTheBreaker() throws Exception {
        catalog.stubFor(get(urlMatching("/api/products/.*")).willReturn(aResponse().withStatus(404)));
        for (int i = 0; i < 10; i++) {
            assertThat(send("/api/products/" + ID).statusCode()).isEqualTo(404);
        }

        assertThat(send("/api/products").statusCode()).isEqualTo(200);
        assertThat(breakers.circuitBreaker("catalog").getState())
                .isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void internalPaths_return404_andReachNoBackend() throws Exception {
        for (String path : List.of("/internal/reservations", "/internal/products/x")) {
            var response = send(path);

            assertThat(response.statusCode()).isEqualTo(404);
            assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                    type -> assertThat(type).startsWith("application/problem+json"));
        }
        assertThat(catalog.getAllServeEvents()).isEmpty();
        assertThat(inventory.getAllServeEvents()).isEmpty();
    }

    @Test
    void pathTraversalToInternal_isNotForwarded() throws Exception {
        for (String path : List.of("/api/../internal/products/x", "/api/%2e%2e/internal/products/x",
                "/api/%2E%2E/internal/products/x", "/api/inventory/..%2F..%2Finternal/reservations")) {
            var response = send(path);

            assertThat(response.statusCode()).as(path).isBetween(400, 499);
        }
        assertThat(received(catalog)).noneMatch(url -> url.toLowerCase().contains("internal"));
        assertThat(received(inventory)).noneMatch(url -> url.toLowerCase().contains("internal"));
    }

    @Test
    void authorizationHeader_isForwarded() throws Exception {
        send("/api/products", "Bearer abc");
        send("/api/inventory/1", "Bearer xyz");

        catalog.verify(getRequestedFor(urlEqualTo("/api/products")).withHeader("Authorization", equalTo("Bearer abc")));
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
        catalog.stubFor(get("/v3/api-docs").willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"m\"}}")));
        inventory.stubFor(get("/v3/api-docs").willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"i\"}}")));

        var fromCatalog = send("/v3/api-docs/catalog");
        var fromInventory = send("/v3/api-docs/inventory");

        assertThat(fromCatalog.statusCode()).isEqualTo(200);
        assertThat(fromCatalog.body()).contains("\"m\"");
        assertThat(fromInventory.statusCode()).isEqualTo(200);
        assertThat(fromInventory.body()).contains("\"i\"");
    }

    @Test
    void orderReads_goToOrderQuery() throws Exception {
        for (String path : List.of("/api/orders", "/api/orders/" + ID, "/api/seller/shops/" + ID + "/orders",
                "/api/seller/shops/" + ID + "/orders/summary?from=2026-12-01")) {
            var response = send(path);

            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.body()).as(path).contains("order-query");
            orderQuery.verify(getRequestedFor(urlEqualTo(path)));
        }
        assertThat(order.getAllServeEvents()).isEmpty();
        assertThat(catalog.getAllServeEvents()).isEmpty();
        assertThat(inventory.getAllServeEvents()).isEmpty();
    }

    @Test
    void orderCommands_goToOrderService() throws Exception {
        List<String> paths = List.of("/api/checkout", "/api/orders/" + ID + "/pay", "/api/orders/" + ID + "/cancel",
                "/api/orders/" + ID + "/confirm", "/api/flash-sales/" + ID + "/orders");
        for (String path : paths) {
            assertThat(postTo(path).statusCode()).as(path).isEqualTo(200);
            order.verify(postRequestedFor(urlEqualTo(path)));
        }
        assertThat(orderQuery.getAllServeEvents()).isEmpty();
        assertThat(catalog.getAllServeEvents()).isEmpty();
        assertThat(inventory.getAllServeEvents()).isEmpty();
    }

    @Test
    void orderQueryTimeouts_openTheBreaker_commandsStillWork() throws Exception {
        orderQuery.stubFor(get(urlMatching("/api/orders.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        for (int i = 0; i < 4; i++) {
            assertThat(send("/api/orders").statusCode()).isEqualTo(503);
        }

        long started = System.nanoTime();
        var response = send("/api/orders");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("Orders cannot be shown right now");
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(elapsedMillis).isLessThan(100);
        assertThat(orderQuery.findAll(anyRequestedFor(anyUrl()))).hasSize(4);
        assertThat(postTo("/api/orders/" + ID + "/pay").statusCode()).isEqualTo(200);
        assertThat(breakers.circuitBreaker("order").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void orderBreakerOpen_readsStillWork() throws Exception {
        breakers.circuitBreaker("order").transitionToOpenState();

        var response = send("/api/orders");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("order-query");
    }

    @Test
    void orderQueryApiDocs_areProxied() throws Exception {
        orderQuery.stubFor(get("/v3/api-docs")
                .willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"q\"}}")));

        var response = send("/v3/api-docs/order-query");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"q\"");
    }

    // The order service answers 503 when the catalog is down during checkout. That is not the order
    // service being down: it must not stop pay, cancel or confirm.
    @Test
    void order503s_doNotOpenTheBreaker() throws Exception {
        order.stubFor(post("/api/checkout").willReturn(aResponse().withStatus(503).withBody("{}")));
        for (int i = 0; i < 10; i++) {
            assertThat(postTo("/api/checkout").statusCode()).isEqualTo(503);
        }

        var response = postTo("/api/orders/abc/pay");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("order");
        assertThat(breakers.circuitBreaker("order").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void orderTimeouts_openTheBreaker_thenFallback503IsFast() throws Exception {
        order.stubFor(post(urlMatching("/api/orders/.*")).willReturn(okJson("{}").withFixedDelay(1000)));
        for (int i = 0; i < 4; i++) {
            assertThat(postTo("/api/orders/abc/pay").statusCode()).isEqualTo(503);
        }

        long started = System.nanoTime();
        var response = postTo("/api/orders/abc/pay");
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("The order service is not responding");
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(elapsedMillis).isLessThan(100);
        assertThat(order.findAll(anyRequestedFor(anyUrl()))).hasSize(4);
    }

    @Test
    void orderApiDocs_areProxied() throws Exception {
        order.stubFor(get("/v3/api-docs").willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"o\"}}")));

        var response = send("/v3/api-docs/order");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"o\"");
    }

    @Test
    void cartPaths_goToTheCartService() throws Exception {
        String id = ID;

        var read = send("/api/cart");
        var write = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/cart/items/" + id))
                .PUT(HttpRequest.BodyPublishers.ofString("{\"quantity\":2}"))
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(read.statusCode()).isEqualTo(200);
        assertThat(read.body()).contains("cart");
        assertThat(write.statusCode()).isEqualTo(200);
        cart.verify(getRequestedFor(urlEqualTo("/api/cart")));
        cart.verify(putRequestedFor(urlEqualTo("/api/cart/items/" + id)));
        assertThat(catalog.getAllServeEvents()).isEmpty();
    }

    @Test
    void cartApiDocs_areRouted() throws Exception {
        cart.stubFor(get("/v3/api-docs").willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"c\"}}")));

        var response = send("/v3/api-docs/cart");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"c\"");
        cart.verify(getRequestedFor(urlEqualTo("/v3/api-docs")));
    }

    private HttpResponse<String> putCartItem() throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/cart/items/" + ID))
                .PUT(HttpRequest.BodyPublishers.ofString("{\"quantity\":1}"))
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postTo(String path) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString());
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
