package com.marketplace.web.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where Keycloak is. The browser and this app may reach it at different addresses: in Compose the
 * browser uses {@code localhost:8180} while the container uses {@code keycloak:8080}.
 *
 * @param browserUrl base URL the browser is sent to (login, logout); also the token issuer
 * @param internalUrl base URL this app calls directly (token, signing keys)
 */
@ConfigurationProperties("marketplace.keycloak")
public record KeycloakProperties(
        @DefaultValue("http://localhost:8180") String browserUrl,
        @DefaultValue("http://localhost:8180") String internalUrl,
        @DefaultValue("marketplace") String realm,
        @DefaultValue("marketplace-web") String clientId) {
}
