package com.marketplace.order.remote;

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
 * The HTTP service groups for the catalog service, the cart service and the inventory service; base URLs and timeouts
 * come from {@code spring.http.serviceclient.<group>.*}. Calls as the order service itself (client
 * credentials), never with the buyer's token: internal endpoints only accept the {@code service} role.
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "catalog", types = CatalogClient.class)
@ImportHttpServices(group = "cart", types = CartClient.class)
@ImportHttpServices(group = "inventory", types = InventoryClient.class)
class RemoteClientsConfig {

    static final String REGISTRATION = "marketplace-order";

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
        // The token belongs to the application, not to whichever buyer is checking out.
        interceptor.setPrincipalResolver(request -> service);
        return groups -> groups.forEachClient((group, builder) -> builder.requestInterceptor(interceptor));
    }
}
