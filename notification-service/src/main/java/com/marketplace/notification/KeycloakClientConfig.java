package com.marketplace.notification;

import com.marketplace.common.security.ServiceToken;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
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
            OAuth2AuthorizedClientService authorizedClients, ObservationRegistry observations) {
        var interceptor = ServiceToken.interceptor(REGISTRATION, registrations, authorizedClients, observations);
        return groups -> groups.forEachClient((group, builder) -> builder.requestInterceptor(interceptor));
    }
}
