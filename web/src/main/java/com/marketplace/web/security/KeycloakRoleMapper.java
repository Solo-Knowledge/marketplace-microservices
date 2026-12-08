package com.marketplace.web.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;

/**
 * Adds ROLE_BUYER / ROLE_SELLER from the ID token's {@code realm_access.roles}, as the API does
 * from the access token. Roles the UI does not know are ignored; the original authorities stay.
 */
class KeycloakRoleMapper implements GrantedAuthoritiesMapper {

    private static final Map<Object, String> AUTHORITIES = Map.of("buyer", "ROLE_BUYER", "seller", "ROLE_SELLER");

    @Override
    public Collection<? extends GrantedAuthority> mapAuthorities(Collection<? extends GrantedAuthority> authorities) {
        Set<GrantedAuthority> mapped = new LinkedHashSet<>(authorities);
        for (GrantedAuthority authority : authorities) {
            if (authority instanceof OidcUserAuthority oidc
                    && oidc.getIdToken().getClaim("realm_access") instanceof Map<?, ?> realmAccess
                    && realmAccess.get("roles") instanceof List<?> roles) {
                roles.stream()
                        .filter(AUTHORITIES::containsKey)
                        .map(role -> new SimpleGrantedAuthority(AUTHORITIES.get(role)))
                        .forEach(mapped::add);
            }
        }
        return mapped;
    }
}
