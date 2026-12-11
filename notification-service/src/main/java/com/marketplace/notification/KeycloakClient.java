package com.marketplace.notification;

import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;

/** Keycloak's admin API; needs the {@code view-users} role of the service account. */
interface KeycloakClient {

    /** Only what the service reads; Keycloak's other fields are ignored. */
    record KeycloakUser(String id, @Nullable String email) {
    }

    @GetExchange("/admin/realms/marketplace/users/{id}")
    KeycloakUser user(@PathVariable String id);
}
