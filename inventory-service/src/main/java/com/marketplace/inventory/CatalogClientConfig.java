package com.marketplace.inventory;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Calls the catalog as the inventory service itself (client credentials), never with the seller's
 * token: the catalog's internal endpoints only accept the {@code service} role.
 */
@Configuration(proxyBeanMethods = false)
class CatalogClientConfig {

    static final String REGISTRATION = "marketplace-inventory";

    @Bean
    CatalogClient catalogClient(
            @Value("${marketplace.catalog.url}") String baseUrl,
            @Value("${marketplace.catalog.connect-timeout:1s}") Duration connectTimeout,
            @Value("${marketplace.catalog.read-timeout:2s}") Duration readTimeout,
            ClientRegistrationRepository registrations, OAuth2AuthorizedClientService authorizedClients) {
        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        requestFactory.setReadTimeout(readTimeout);

        var restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .requestInterceptor(serviceToken(registrations, authorizedClients))
                .build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient)).build()
                .createClient(CatalogClient.class);
    }

    private static OAuth2ClientHttpRequestInterceptor serviceToken(ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients) {
        // Works outside a user request too, and caches one token for the whole service.
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder().clientCredentials().build());
        var service = new AnonymousAuthenticationToken(REGISTRATION, REGISTRATION,
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

        var interceptor = new OAuth2ClientHttpRequestInterceptor(manager);
        interceptor.setClientRegistrationIdResolver(request -> REGISTRATION);
        // The token belongs to the service, not to whichever seller triggered the call.
        interceptor.setPrincipalResolver(request -> service);
        return interceptor;
    }
}
