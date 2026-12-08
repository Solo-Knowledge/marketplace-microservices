package com.marketplace.order;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.marketplace.order.Shopping.read;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.marketplace.TestcontainersConfiguration;
import java.util.UUID;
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

/**
 * Scenario M1, an inconsistency kept on purpose in phase 3 and resolved in phase 4: the payment
 * service charges the buyer, but its answer arrives after the order module stopped waiting. The order
 * is cancelled and the stock returned, while the money is gone. Reproduced on Compose by
 * {@code scripts/demo-payment-timeout.sh}.
 */
@SpringBootTest(properties = {RemoteStubs.TOKEN_URI, "spring.http.serviceclient.payment.read-timeout=300ms"})
@EnableWireMock(@ConfigureWireMock(name = "remote",
        baseUrlProperties = {RemoteStubs.INVENTORY_URL, RemoteStubs.PAYMENT_URL}))
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PaymentTimeoutTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @InjectWireMock("remote")
    WireMockServer server;

    @Test
    void paymentSlowerThanTimeout_chargedButOrderCancelled() {
        var shopping = new Shopping(mvc, jdbcTemplate);
        shopping.clean();
        var remote = new RemoteStubs(server).happyPath();
        // The payment service succeeds, three read timeouts too late.
        remote.chargeAnswers(okJson("{\"paymentId\":\"%s\",\"status\":\"SUCCEEDED\"}".formatted(UUID.randomUUID()))
                .withFixedDelay(900));
        var product = shopping.product("s1", shopping.shop("s1"), "10.00");
        shopping.addToCart("b1", product, 1);

        var result = shopping.checkout("b1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.orders[0].status").isEqualTo("CANCELLED");
        assertThat(result).bodyJson().extractingPath("$.orders[0].cancelReason").isEqualTo("PAYMENT_UNAVAILABLE");
        String orderId = read(result, "$.orders[0].orderId");
        server.verify(1, postRequestedFor(urlEqualTo("/internal/reservations/%s/release".formatted(orderId))));
        // The one charge request did reach the payment service, which recorded it as SUCCEEDED.
        assertThat(remote.chargeCalls()).isEqualTo(1);
        assertThat(remote.commitCalls()).isZero();
    }
}
