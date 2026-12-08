package com.marketplace.common.security;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/** The user of the current request, identified by the token's {@code sub} claim. */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static String id() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt && jwt.getSubject() != null) {
            return jwt.getSubject();
        }
        throw new IllegalStateException("No authenticated user on this request");
    }
}
