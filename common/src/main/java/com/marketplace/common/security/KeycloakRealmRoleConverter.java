package com.marketplace.common.security;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** Maps Keycloak realm roles to authorities. Roles the application does not know are ignored. */
public class KeycloakRealmRoleConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

    private static final Map<Object, String> AUTHORITIES = Map.of("buyer", "ROLE_BUYER", "seller", "ROLE_SELLER",
            "service", "ROLE_SERVICE");

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        if (jwt.getClaim("realm_access") instanceof Map<?, ?> realmAccess
                && realmAccess.get("roles") instanceof List<?> roles) {
            return roles.stream()
                    .filter(AUTHORITIES::containsKey)
                    .<GrantedAuthority>map(role -> new SimpleGrantedAuthority(AUTHORITIES.get(role)))
                    .toList();
        }
        return List.of();
    }
}
