package com.marketplace.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/** No Redis here at all: with the limit off, the gateway never asks for one. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "marketplace.gateway.rate-limit.enabled=false", "spring.data.redis.port=1"})
@EnableWireMock(@ConfigureWireMock(name = "order", baseUrlProperties = "ORDER_URL"))
class RateLimitDisabledTests {

    @LocalServerPort
    int port;

    @InjectWireMock("order")
    WireMockServer order;

    @Test
    void disabled_neverLimits() throws Exception {
        order.stubFor(post(anyUrl()).willReturn(okJson("{\"from\":\"order\"}")));
        var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        String sub = UUID.randomUUID().toString();

        for (int i = 0; i < 30; i++) {
            var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/checkout"))
                    .header("Authorization", TestJwts.bearer(sub)).POST(HttpRequest.BodyPublishers.noBody())
                    .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).as("request %d", i + 1).isEqualTo(200);
        }
    }
}
