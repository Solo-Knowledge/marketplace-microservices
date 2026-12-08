package com.marketplace.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ReservationApiTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("TRUNCATE stock_items, reservations");
        jdbcTemplate.update("INSERT INTO stock_items VALUES (?, ?, 3, 0, 0, now())", productId, UUID.randomUUID());
    }

    @Test
    void reserve_asService_returnsReservedThenInsufficient() {
        var first = reserve(as("ROLE_SERVICE"), UUID.randomUUID(), 2);

        assertThat(first).hasStatusOk();
        assertThat(first).bodyJson().extractingPath("$.status").isEqualTo("RESERVED");

        var second = reserve(as("ROLE_SERVICE"), UUID.randomUUID(), 2);

        assertThat(second).hasStatusOk();
        assertThat(second).bodyJson().extractingPath("$.status").isEqualTo("INSUFFICIENT");
        assertThat(second).bodyJson().extractingPath("$.shortOf").isEqualTo(List.of(productId.toString()));
    }

    @Test
    void commitAndRelease_return204() {
        var committed = UUID.randomUUID();
        var released = UUID.randomUUID();
        assertThat(reserve(as("ROLE_SERVICE"), committed, 1)).hasStatusOk();
        assertThat(reserve(as("ROLE_SERVICE"), released, 1)).hasStatusOk();

        assertThat(action(as("ROLE_SERVICE"), committed, "commit")).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(action(as("ROLE_SERVICE"), released, "release")).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(action(as("ROLE_SERVICE"), UUID.randomUUID(), "release")).hasStatus(HttpStatus.NO_CONTENT);

        var row = jdbcTemplate.queryForMap("SELECT available, reserved FROM stock_items WHERE product_id = ?",
                productId);
        assertThat(row).containsEntry("available", 2).containsEntry("reserved", 0);
    }

    @Test
    void reserve_invalidBody_returns400() {
        var result = mvc.post().uri("/internal/reservations").with(as("ROLE_SERVICE")).contentType(APPLICATION_JSON)
                .content("{\"orderId\":\"%s\",\"lines\":[]}".formatted(UUID.randomUUID())).exchange();

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    @Test
    void internalEndpoints_rejectUserTokens() {
        for (String role : List.of("ROLE_BUYER", "ROLE_SELLER")) {
            assertThat(reserve(as(role), UUID.randomUUID(), 1)).hasStatus(HttpStatus.FORBIDDEN);
            assertThat(action(as(role), UUID.randomUUID(), "commit")).hasStatus(HttpStatus.FORBIDDEN);
            assertThat(action(as(role), UUID.randomUUID(), "release")).hasStatus(HttpStatus.FORBIDDEN);
        }
    }

    // The gateway serves these in its Swagger UI, for anyone.
    @Test
    void apiDocs_arePublic() {
        assertThat(mvc.get().uri("/v3/api-docs").exchange()).hasStatusOk()
                .bodyJson().extractingPath("$.paths['/api/inventory/{productId}']").isNotNull();
        // Relative, so Swagger UI calls whatever host served the document: the gateway.
        assertThat(mvc.get().uri("/v3/api-docs").exchange()).bodyJson().extractingPath("$.servers[0].url")
                .isEqualTo("/");
    }

    @Test
    void reserve_withoutToken_returns401() {
        var result = mvc.post().uri("/internal/reservations").contentType(APPLICATION_JSON)
                .content(body(UUID.randomUUID(), 1)).exchange();

        assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
    }

    private MvcTestResult reserve(RequestPostProcessor caller, UUID orderId, int quantity) {
        return mvc.post().uri("/internal/reservations").with(caller).contentType(APPLICATION_JSON)
                .content(body(orderId, quantity)).exchange();
    }

    private MvcTestResult action(RequestPostProcessor caller, UUID orderId, String action) {
        return mvc.post().uri("/internal/reservations/{orderId}/{action}", orderId, action).with(caller).exchange();
    }

    private String body(UUID orderId, int quantity) {
        return "{\"orderId\":\"%s\",\"lines\":[{\"productId\":\"%s\",\"quantity\":%d}]}"
                .formatted(orderId, productId, quantity);
    }

    private static RequestPostProcessor as(String role) {
        return jwt().jwt(token -> token.subject("caller")).authorities(new SimpleGrantedAuthority(role));
    }
}
