package com.marketplace.order.remote;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.TestcontainersConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/** Breaker, bulkhead and retry around the calls to inventory and payment, with small test settings. */
@SpringBootTest(properties = {
        ResilienceTests.TOKEN_URI,
        "spring.http.serviceclient.inventory.read-timeout=300ms",
        "spring.http.serviceclient.payment.read-timeout=300ms",
        "resilience4j.circuitbreaker.configs.default.sliding-window-size=4",
        "resilience4j.circuitbreaker.configs.default.minimum-number-of-calls=4",
        "resilience4j.circuitbreaker.configs.default.wait-duration-in-open-state=500ms",
        "resilience4j.circuitbreaker.configs.default.permitted-number-of-calls-in-half-open-state=1",
        "resilience4j.bulkhead.configs.default.max-concurrent-calls=2"})
@EnableWireMock(@ConfigureWireMock(name = "remote", baseUrlProperties = {
        "spring.http.serviceclient.inventory.base-url", "spring.http.serviceclient.payment.base-url"}))
@Import(TestcontainersConfiguration.class)
class ResilienceTests {

    static final String TOKEN_URI = "spring.security.oauth2.client.provider.keycloak.token-uri="
            + "${spring.http.serviceclient.inventory.base-url}/realms/marketplace/protocol/openid-connect/token";

    @Autowired
    RemoteInventory inventory;

    @Autowired
    RemotePayment payment;

    @Autowired
    CircuitBreakerRegistry breakers;

    @InjectWireMock("remote")
    WireMockServer server;

    @BeforeEach
    void setUp() {
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        server.stubFor(post("/realms/marketplace/protocol/openid-connect/token").willReturn(
                okJson("{\"access_token\":\"t\",\"token_type\":\"Bearer\",\"expires_in\":300}")));
    }

    @Test
    void reserve_retriedAfter503_succeedsOnce() {
        server.stubFor(post("/internal/reservations").inScenario("flaky").whenScenarioStateIs(STARTED)
                .willReturn(serviceUnavailable()).willSetStateTo("recovered"));
        server.stubFor(post("/internal/reservations").inScenario("flaky").whenScenarioStateIs("recovered")
                .willReturn(okJson("{\"status\":\"RESERVED\"}")));

        assertThat(reserve()).isEqualTo(new ReserveOutcome.Reserved());

        assertThat(reserveRequests()).isEqualTo(2);
    }

    @Test
    void charge_isNeverRetried() {
        server.stubFor(post("/internal/payments").willReturn(serverError()));

        assertThat(charge()).isEqualTo(new ChargeOutcome.Unavailable());

        assertThat(server.findAll(postRequestedFor(urlEqualTo("/internal/payments")))).hasSize(1);
    }

    @Test
    void breakerOpens_afterFailures_andFailsFast() {
        server.stubFor(post("/internal/reservations").willReturn(serviceUnavailable()));
        // Each reserve is tried up to three times; the fourth recorded failure opens the breaker,
        // and from then on nothing reaches the inventory service.
        IntStream.range(0, 4).forEach(i -> assertThat(reserve()).isEqualTo(new ReserveOutcome.Unavailable()));
        assertThat(breakers.circuitBreaker("inventory").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int requestsSoFar = reserveRequests();

        long started = System.nanoTime();
        var outcome = reserve();
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertThat(outcome).isEqualTo(new ReserveOutcome.Unavailable());
        assertThat(elapsedMillis).isLessThan(50);
        assertThat(requestsSoFar).isEqualTo(4);
        assertThat(reserveRequests()).isEqualTo(requestsSoFar);
    }

    @Test
    void breakerCloses_afterBackendRecovers() throws InterruptedException {
        server.stubFor(post("/internal/reservations").willReturn(serviceUnavailable()));
        IntStream.range(0, 2).forEach(i -> reserve());
        assertThat(breakers.circuitBreaker("inventory").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        server.stubFor(post("/internal/reservations").willReturn(okJson("{\"status\":\"RESERVED\"}")));
        Thread.sleep(600);

        assertThat(reserve()).isEqualTo(new ReserveOutcome.Reserved());
        assertThat(breakers.circuitBreaker("inventory").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void bulkheadFull_rejectsExtraCallsImmediately() {
        server.stubFor(post("/internal/reservations")
                .willReturn(okJson("{\"status\":\"RESERVED\"}").withFixedDelay(200)));

        var start = new CountDownLatch(1);
        List<Object[]> results;
        try (var executor = Executors.newFixedThreadPool(3)) {
            var running = IntStream.range(0, 3).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                long started = System.nanoTime();
                var outcome = reserve();
                return new Object[] {outcome, (System.nanoTime() - started) / 1_000_000};
            }, executor)).toList();
            start.countDown();
            results = running.stream().map(CompletableFuture::join).toList();
        }

        assertThat(results).filteredOn(result -> result[0] instanceof ReserveOutcome.Reserved).hasSize(2);
        assertThat(results).filteredOn(result -> result[0] instanceof ReserveOutcome.Unavailable).singleElement()
                .satisfies(rejected -> assertThat((long) rejected[1]).isLessThan(100));
        assertThat(reserveRequests()).isEqualTo(2);
    }

    private ReserveOutcome reserve() {
        return inventory.reserve(UUID.randomUUID(), Map.of(UUID.randomUUID(), 1));
    }

    private ChargeOutcome charge() {
        return payment.charge(UUID.randomUUID(), "b1", new BigDecimal("10.00"));
    }

    private int reserveRequests() {
        return server.findAll(postRequestedFor(urlEqualTo("/internal/reservations"))).size();
    }
}
