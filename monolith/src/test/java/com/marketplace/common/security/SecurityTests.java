package com.marketplace.common.security;

import static com.marketplace.TestUsers.buyer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import com.marketplace.TestcontainersConfiguration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SecurityTests {

    @Autowired
    MockMvcTester mvc;

    // Stands in for Keycloak's signature check; everything after it is real.
    @MockitoBean
    JwtDecoder jwtDecoder;

    // The gateway serves these in its Swagger UI, for anyone.
    @Test
    void apiDocs_arePublic() {
        assertThat(mvc.get().uri("/v3/api-docs").exchange()).hasStatusOk()
                .bodyJson().extractingPath("$.paths['/api/products']").isNotNull();
        // Relative, so Swagger UI calls whatever host served the document: the gateway.
        assertThat(mvc.get().uri("/v3/api-docs").exchange()).bodyJson().extractingPath("$.servers[0].url")
                .isEqualTo("/");
    }

    @Test
    void createShop_withoutToken_returns401Problem() {
        var result = createShop().exchange();

        assertProblem(result, HttpStatus.UNAUTHORIZED);
        assertThat(result.getResponse().getHeader("WWW-Authenticate")).startsWith("Bearer");
    }

    @Test
    void createShop_withRejectedToken_returns401Problem() {
        when(jwtDecoder.decode("forged")).thenThrow(new BadJwtException("bad signature"));

        var result = createShop().header("Authorization", "Bearer forged").exchange();

        assertProblem(result, HttpStatus.UNAUTHORIZED);
    }

    @Test
    void createShop_asBuyer_returns403Problem() {
        assertProblem(createShop().with(buyer("b1")).exchange(), HttpStatus.FORBIDDEN);
    }

    @Test
    void bearerToken_withSellerRealmRole_canCreateShop() {
        when(jwtDecoder.decode("good")).thenReturn(Jwt.withTokenValue("good").header("alg", "RS256")
                .subject("seller-sub").claim("realm_access", Map.of("roles", List.of("seller"))).build());

        var result = createShop().header("Authorization", "Bearer good").exchange();

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).bodyJson().extractingPath("$.ownerId").isEqualTo("seller-sub");
    }

    @Test
    void unlistedPath_isDenied() {
        assertProblem(mvc.get().uri("/api/anything").with(buyer("b1")).exchange(), HttpStatus.FORBIDDEN);
    }

    @Test
    void listShops_withoutToken_returns200() {
        assertThat(mvc.get().uri("/api/shops")).hasStatusOk();
    }

    @Test
    void health_withoutToken_returns200() {
        assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
    }

    @Test
    void realmRoles_areMappedToAuthorities() {
        var token = Jwt.withTokenValue("t").header("alg", "RS256")
                .claim("realm_access", Map.of("roles", List.of("seller", "offline_access"))).build();

        assertThat(new KeycloakRealmRoleConverter().convert(token))
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_SELLER");
    }

    @Test
    void tokenWithoutRealmAccess_hasNoAuthorities() {
        var token = Jwt.withTokenValue("t").header("alg", "RS256").subject("x").build();

        assertThat(new KeycloakRealmRoleConverter().convert(token)).isEmpty();
    }

    private MockMvcTester.MockMvcRequestBuilder createShop() {
        var slug = "sec-" + UUID.randomUUID().toString().substring(0, 8);
        return mvc.post().uri("/api/shops").contentType(APPLICATION_JSON)
                .content("{\"name\":\"S\",\"slug\":\"%s\"}".formatted(slug));
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(status.value());
    }
}
