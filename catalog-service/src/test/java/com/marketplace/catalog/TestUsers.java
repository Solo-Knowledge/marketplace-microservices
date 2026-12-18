package com.marketplace.catalog;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Requests authenticated as a Keycloak user, without needing Keycloak. */
public final class TestUsers {

    private TestUsers() {
    }

    public static RequestPostProcessor buyer(String sub) {
        return user(sub, "ROLE_BUYER");
    }

    public static RequestPostProcessor seller(String sub) {
        return user(sub, "ROLE_SELLER");
    }

    /** Another service calling with its own client-credentials token. */
    public static RequestPostProcessor service() {
        return user("service-account", "ROLE_SERVICE");
    }

    private static RequestPostProcessor user(String sub, String role) {
        return jwt().jwt(token -> token.subject(sub)).authorities(new SimpleGrantedAuthority(role));
    }
}
