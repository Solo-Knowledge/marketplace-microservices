package com.marketplace.orderquery;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Requests authenticated as a Keycloak user, without needing Keycloak. */
final class TestUsers {

    private TestUsers() {
    }

    static RequestPostProcessor buyer(String sub) {
        return user(sub, "ROLE_BUYER");
    }

    static RequestPostProcessor seller(String sub) {
        return user(sub, "ROLE_SELLER");
    }

    private static RequestPostProcessor user(String sub, String role) {
        return jwt().jwt(token -> token.subject(sub)).authorities(new SimpleGrantedAuthority(role));
    }
}
