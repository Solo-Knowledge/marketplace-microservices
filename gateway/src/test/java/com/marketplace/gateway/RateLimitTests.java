package com.marketplace.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.GenericContainer;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        TestcontainersConfiguration.NO_REDIS_USER, TestcontainersConfiguration.NO_REDIS_PASSWORD})
@EnableWireMock({
        @ConfigureWireMock(name = "catalog", baseUrlProperties = "CATALOG_URL"),
        @ConfigureWireMock(name = "order", baseUrlProperties = "ORDER_URL"),
        @ConfigureWireMock(name = "orderQuery", baseUrlProperties = "ORDER_QUERY_URL")})
@Import(TestcontainersConfiguration.class)
class RateLimitTests {

    static final String ID = "7f3c1c1e-0000-4000-8000-000000000001";

    @LocalServerPort
    int port;

    @InjectWireMock("order")
    WireMockServer order;

    @InjectWireMock("orderQuery")
    WireMockServer orderQuery;

    @InjectWireMock("catalog")
    WireMockServer catalog;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redis;

    final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void setUp() throws Exception {
        order.resetAll();
        catalog.resetAll();
        order.stubFor(post(anyUrl()).willReturn(okJson("{\"from\":\"order\"}")));
        orderQuery.resetAll();
        orderQuery.stubFor(get(anyUrl()).willReturn(okJson("{\"from\":\"order-query\"}")));
        catalog.stubFor(post(anyUrl()).willReturn(okJson("{\"from\":\"catalog\"}")));
        // Warms up the route, the proxy and the Redis connection, so the timed bursts below run fast.
        for (int i = 0; i < 3; i++) {
            postAs("/api/checkout", newSub());
        }
        order.resetRequests();
    }

    @Test
    void overTheLimit_is429WithRetryAfter() throws Exception {
        String sub = newSub();
        for (int i = 0; i < 10; i++) {
            assertThat(postAs("/api/checkout", sub).statusCode()).as("request %d", i + 1).isEqualTo(200);
        }

        var response = postAs("/api/checkout", sub);

        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(response.body()).contains("Too many requests, try again in a few seconds");
        assertThat(response.headers().firstValue("Retry-After")).hasValueSatisfying(
                seconds -> assertThat(Integer.parseInt(seconds)).isGreaterThanOrEqualTo(1));
        assertThat(order.findAll(postRequestedFor(urlEqualTo("/api/checkout")))).hasSize(10);
    }

    @Test
    void anotherBuyer_isNotAffected() throws Exception {
        String a = newSub();
        exhaust(a);

        assertThat(postAs("/api/checkout", a).statusCode()).isEqualTo(429);
        assertThat(postAs("/api/checkout", newSub()).statusCode()).isEqualTo(200);
    }

    @Test
    void checkoutBuyNowAndPay_shareOneBucket() throws Exception {
        String sub = newSub();
        for (int i = 0; i < 4; i++) {
            assertThat(postAs("/api/checkout", sub).statusCode()).isEqualTo(200);
        }
        for (int i = 0; i < 3; i++) {
            assertThat(postAs("/api/flash-sales/" + ID + "/orders", sub).statusCode()).isEqualTo(200);
        }
        for (int i = 0; i < 3; i++) {
            assertThat(postAs("/api/orders/" + ID + "/pay", sub).statusCode()).isEqualTo(200);
        }

        assertThat(postAs("/api/orders/" + ID + "/pay", sub).statusCode()).isEqualTo(429);
    }

    @Test
    void reads_areNotLimited() throws Exception {
        String sub = newSub();
        for (int i = 0; i < 30; i++) {
            assertThat(send(HttpRequest.newBuilder(uri("/api/orders")).header("Authorization", TestJwts.bearer(sub)))
                    .statusCode()).as("request %d", i + 1).isEqualTo(200);
        }
    }

    @Test
    void tokensComeBack_overTime() throws Exception {
        String sub = newSub();
        exhaust(sub);
        assertThat(postAs("/api/checkout", sub).statusCode()).isEqualTo(429);

        Thread.sleep(1100);

        for (int i = 0; i < 5; i++) {
            assertThat(postAs("/api/checkout", sub).statusCode()).as("request %d", i + 1).isEqualTo(200);
        }
    }

    @Test
    void noToken_isPassedThrough() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(send(HttpRequest.newBuilder(uri("/api/checkout")).POST(HttpRequest.BodyPublishers.noBody()))
                    .statusCode()).isEqualTo(200);
        }
        // Unreadable tokens are the services' problem (401), not the gateway's.
        String noSub = TestJwts.encode("{}") + "." + TestJwts.encode("{\"name\":\"x\"}") + ".x";
        String notJson = TestJwts.encode("{}") + "." + TestJwts.encode("not json") + ".x";
        for (String authorization : List.of("Bearer garbage", "Basic dXNlcjpwYXNz", "Bearer " + noSub,
                "Bearer " + notJson, "Bearer a.%%%.b")) {
            for (int i = 0; i < 12; i++) {
                assertThat(send(HttpRequest.newBuilder(uri("/api/checkout"))
                        .header("Authorization", authorization).POST(HttpRequest.BodyPublishers.noBody()))
                        .statusCode()).as(authorization).isEqualTo(200);
            }
        }
        assertThat(order.findAll(postRequestedFor(urlEqualTo("/api/checkout")))).hasSize(20 + 5 * 12);
    }

    @Test
    void redisDown_letsRequestsThrough() throws Exception {
        String sub = newSub();
        var docker = redis.getDockerClient();
        docker.pauseContainerCmd(redis.getContainerId()).exec();
        try {
            for (int i = 0; i < 20; i++) {
                assertThat(postAs("/api/checkout", sub).statusCode()).as("request %d", i + 1).isEqualTo(200);
            }
        } finally {
            docker.unpauseContainerCmd(redis.getContainerId()).exec();
        }
        assertThat(order.findAll(postRequestedFor(urlEqualTo("/api/checkout")))).hasSize(20);
    }

    @Test
    void buyNow_isRoutedToOrder() throws Exception {
        var response = postAs("/api/flash-sales/" + ID + "/orders", newSub());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("order");
        order.verify(postRequestedFor(urlEqualTo("/api/flash-sales/" + ID + "/orders")));
        assertThat(catalog.getAllServeEvents()).isEmpty();
    }

    // Spends the whole burst; the caller checks the next request is turned away.
    private void exhaust(String sub) throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(postAs("/api/checkout", sub).statusCode()).isEqualTo(200);
        }
    }

    private HttpResponse<String> postAs(String path, String sub) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(uri(path)).header("Authorization", TestJwts.bearer(sub))
                .POST(HttpRequest.BodyPublishers.noBody()));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return http.send(request.timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static String newSub() {
        return UUID.randomUUID().toString();
    }
}
