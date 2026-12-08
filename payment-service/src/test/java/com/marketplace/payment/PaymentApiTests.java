package com.marketplace.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PaymentApiTests {

    @Autowired
    MockMvcTester mvc;

    final UUID orderId = UUID.randomUUID();

    @Test
    void charge_asService_returnsSucceeded() {
        var result = charge(as("ROLE_SERVICE"), "19.99");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
        assertThat(result).bodyJson().extractingPath("$.paymentId").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.declineReason").isNull();
    }

    @Test
    void charge_overLimit_returnsDeclinedWithReason() {
        var result = charge(as("ROLE_SERVICE"), "10000.01");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("DECLINED");
        assertThat(result).bodyJson().extractingPath("$.declineReason")
                .isEqualTo("Amount exceeds fake card limit");
    }

    @Test
    void charge_sameOrderTwice_returns409() {
        assertThat(charge(as("ROLE_SERVICE"), "10.00")).hasStatusOk();

        var second = charge(as("ROLE_SERVICE"), "10.00");

        assertThat(second).hasStatus(HttpStatus.CONFLICT).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    @Test
    void charge_invalidBody_returns400() {
        var result = mvc.post().uri("/internal/payments").with(as("ROLE_SERVICE")).contentType(APPLICATION_JSON)
                .content("{\"orderId\":\"%s\",\"buyerId\":\"b1\",\"amount\":-1}".formatted(orderId)).exchange();

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    @Test
    void internalEndpoints_rejectUserTokens() {
        assertThat(charge(as("ROLE_BUYER"), "10.00")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(charge(as("ROLE_SELLER"), "10.00")).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void charge_withoutToken_returns401() {
        var result = mvc.post().uri("/internal/payments").contentType(APPLICATION_JSON).content(body("10.00"))
                .exchange();

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    private MvcTestResult charge(RequestPostProcessor caller, String amount) {
        return mvc.post().uri("/internal/payments").with(caller).contentType(APPLICATION_JSON).content(body(amount))
                .exchange();
    }

    private String body(String amount) {
        return "{\"orderId\":\"%s\",\"buyerId\":\"b1\",\"amount\":%s}".formatted(orderId, amount);
    }

    private static RequestPostProcessor as(String role) {
        return jwt().jwt(token -> token.subject("caller")).authorities(new SimpleGrantedAuthority(role));
    }
}
