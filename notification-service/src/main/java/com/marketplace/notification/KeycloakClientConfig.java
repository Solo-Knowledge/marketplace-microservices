package com.marketplace.notification;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * The HTTP service group for Keycloak's admin API; base URL and timeouts come from
 * {@code spring.http.serviceclient.keycloak.*}. Calls as the notification service itself (client
 * credentials), never with the buyer's token: the admin API needs the {@code view-users} role of the service account.
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "keycloak", types = KeycloakClient.class)
class KeycloakClientConfig {

    static final String REGISTRATION = "marketplace-notification";

    @Bean
    RestClientHttpServiceGroupConfigurer serviceTokenForRemoteCalls(ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients) {
        // Works outside a user request too, and caches one token for the whole application.
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder().clientCredentials().build());
        var service = new AnonymousAuthenticationToken(REGISTRATION, REGISTRATION,
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

        var interceptor = new OAuth2ClientHttpRequestInterceptor(manager);
        interceptor.setClientRegistrationIdResolver(request -> REGISTRATION);
        // The token belongs to the application, not to whichever user triggered the email.
        interceptor.setPrincipalResolver(request -> service);
        return groups -> groups.forEachClient((group, builder) -> builder.requestInterceptor(interceptor));
    }
}
