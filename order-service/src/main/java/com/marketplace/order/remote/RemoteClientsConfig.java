package com.marketplace.order.remote;

import com.marketplace.common.security.ServiceToken;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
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
            OAuth2AuthorizedClientService authorizedClients, ObservationRegistry observations) {
        var interceptor = ServiceToken.interceptor(REGISTRATION, registrations, authorizedClients, observations);
        return groups -> groups.forEachClient((group, builder) -> builder.requestInterceptor(interceptor));
    }
}
