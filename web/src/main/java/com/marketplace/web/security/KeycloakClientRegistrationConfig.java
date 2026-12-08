package com.marketplace.web.security;

import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

/**
 * The Keycloak client, declared endpoint by endpoint instead of discovered through issuer-uri:
 * discovery would hand back {@code localhost} URLs that a container cannot reach.
 */
@Configuration
class KeycloakClientRegistrationConfig {

    static final String REGISTRATION_ID = "keycloak";

    @Bean
    ClientRegistrationRepository clientRegistrationRepository(KeycloakProperties keycloak) {
        return new InMemoryClientRegistrationRepository(registration(keycloak));
    }

    static ClientRegistration registration(KeycloakProperties keycloak) {
        String issuer = keycloak.browserUrl() + "/realms/" + keycloak.realm();
        String browserEndpoints = issuer + "/protocol/openid-connect";
        String internalEndpoints = keycloak.internalUrl() + "/realms/" + keycloak.realm() + "/protocol/openid-connect";
        return ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(keycloak.clientId())
                // Public client: PKCE is turned on automatically, so no secret lives in the repo.
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile")
                .authorizationUri(browserEndpoints + "/auth")
                .tokenUri(internalEndpoints + "/token")
                .jwkSetUri(internalEndpoints + "/certs")
                // No user-info URI: every claim the UI needs is already in the ID token.
                .issuerUri(issuer)
                .userNameAttributeName("preferred_username")
                .providerConfigurationMetadata(Map.of("end_session_endpoint", browserEndpoints + "/logout"))
                .clientName("Keycloak")
                .build();
    }
}
