package com.marketplace.web.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;

class KeycloakRoleMapperTests {

    private final KeycloakRoleMapper mapper = new KeycloakRoleMapper();

    @Test
    void mapsKnownRealmRolesFromIdToken() {
        var authorities = mapper.mapAuthorities(List.of(oidcAuthority(Map.of("realm_access",
                Map.of("roles", List.of("buyer", "offline_access"))))));
        assertThat(authorities).extracting(GrantedAuthority::getAuthority).contains("ROLE_BUYER")
                .doesNotContain("ROLE_SELLER", "ROLE_OFFLINE_ACCESS");
    }

    @Test
    void noRealmAccessClaim_mapsNoRole() {
        var authorities = mapper.mapAuthorities(List.of(oidcAuthority(Map.of())));
        assertThat(authorities).extracting(GrantedAuthority::getAuthority)
                .doesNotContain("ROLE_BUYER", "ROLE_SELLER");
    }

    private static OidcUserAuthority oidcAuthority(Map<String, Object> claims) {
        Map<String, Object> all = new HashMap<>(claims);
        all.put("sub", "user-1");
        Instant now = Instant.now();
        return new OidcUserAuthority(new OidcIdToken("id-token", now, now.plusSeconds(60), all));
    }
}
