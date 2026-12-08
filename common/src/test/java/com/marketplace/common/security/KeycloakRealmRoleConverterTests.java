package com.marketplace.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class KeycloakRealmRoleConverterTests {

    private final KeycloakRealmRoleConverter converter = new KeycloakRealmRoleConverter();

    @Test
    void mapsServiceRole() {
        assertThat(converter.convert(tokenWithRoles("service")))
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_SERVICE");
    }

    @Test
    void mapsBuyerAndSeller() {
        assertThat(converter.convert(tokenWithRoles("buyer", "seller", "offline_access")))
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_BUYER", "ROLE_SELLER");
    }

    @Test
    void noRealmAccess_isEmpty() {
        var token = Jwt.withTokenValue("t").header("alg", "RS256").subject("x").build();

        assertThat(converter.convert(token)).isEmpty();
    }

    private static Jwt tokenWithRoles(String... roles) {
        return Jwt.withTokenValue("t").header("alg", "RS256").subject("x")
                .claim("realm_access", Map.of("roles", List.of(roles))).build();
    }
}
