package com.marketplace.notification;

import com.marketplace.common.messaging.TransientFailureException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/**
 * Finds the email address of a user in Keycloak. Addresses found are remembered for the life of the process
 * without expiry: the demo never changes an email (a known limit).
 */
@Component
class Recipients {

    private static final Logger log = LoggerFactory.getLogger(Recipients.class);

    private final KeycloakClient keycloak;
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();

    Recipients(KeycloakClient keycloak) {
        this.keycloak = keycloak;
    }

    /**
     * @return the address, or empty if the user is gone or has none
     * @throws TransientFailureException if Keycloak did not give a usable answer
     */
    Optional<String> emailOf(String userId) {
        String cached = cache.get(userId);
        if (cached != null) {
            return Optional.of(cached);
        }
        try {
            String email = keycloak.user(userId).email();
            if (email == null || email.isBlank()) {
                log.warn("User {} has no email address", userId);
                return Optional.empty();
            }
            cache.put(userId, email);
            return Optional.of(email);
        } catch (HttpClientErrorException.NotFound e) {
            log.warn("User {} is unknown to Keycloak", userId);
            return Optional.empty();
        } catch (RestClientException | OAuth2AuthorizationException e) {
            // Unreachable, 5xx, or the token was refused (401, 403): all may heal.
            throw new TransientFailureException("Cannot look up the email of " + userId, e);
        }
    }
}
