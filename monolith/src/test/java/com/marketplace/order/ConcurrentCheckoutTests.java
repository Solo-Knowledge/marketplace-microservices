package com.marketplace.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.TestcontainersConfiguration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/** Overselling under concurrency is the inventory service's job now: see its ConcurrentReserveTests. */
@SpringBootTest(properties = RemoteStubs.TOKEN_URI)
@EnableWireMock(@ConfigureWireMock(name = "remote",
        baseUrlProperties = {RemoteStubs.INVENTORY_URL, RemoteStubs.PAYMENT_URL}))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ConcurrentCheckoutTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("remote")
    WireMockServer server;

    // Enable this when checkout becomes idempotent. Today both requests read the full cart and both pay.
    @Disabled("Known issue: scenario K3, planned for phase 5")
    @Test
    void sameBuyerCheckingOutTwiceAtOnce_paysOnce() {
        var shopping = new Shopping(mvc, jdbcTemplate);
        shopping.clean();
        var remote = new RemoteStubs(server).happyPath();
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 1);

        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var running = IntStream.range(0, 2).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                return shopping.checkout("b1");
            }, executor)).toList();
            start.countDown();
            running.forEach(CompletableFuture::join);
        }

        assertThat(remote.chargeCalls()).isEqualTo(1);
    }
}
