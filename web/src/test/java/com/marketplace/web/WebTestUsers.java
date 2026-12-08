package com.marketplace.web;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Client;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;

import java.time.Instant;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Signed-in users for MockMvc: an OIDC login through the {@code keycloak} registration. */
public final class WebTestUsers {

    private WebTestUsers() {
    }

    public static RequestPostProcessor buyer(String sub) {
        return user(sub, "ROLE_BUYER");
    }

    public static RequestPostProcessor seller(String sub) {
        return user(sub, "ROLE_SELLER");
    }

    private static RequestPostProcessor user(String sub, String role) {
        Instant now = Instant.now();
        RequestPostProcessor login = oidcLogin()
                .clientRegistration(registration())
                .idToken(token -> token.subject(sub).claim("preferred_username", sub))
                .authorities(new SimpleGrantedAuthority(role));
        // oidcLogin() always stores the access token "access-token"; this overwrites the stored client
        // so tests can see which user's token reaches the API.
        RequestPostProcessor client = oauth2Client("keycloak")
                .clientRegistration(registration())
                .principalName(sub)
                .accessToken(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "token-" + sub, now,
                        now.plusSeconds(300)));
        return request -> client.postProcessRequest(login.postProcessRequest(request));
    }

    private static ClientRegistration registration() {
        return ClientRegistration.withRegistrationId("keycloak")
                .clientId("marketplace-web")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("http://localhost:8180/realms/marketplace/protocol/openid-connect/auth")
                .tokenUri("http://localhost:8180/realms/marketplace/protocol/openid-connect/token")
                .build();
    }
}
