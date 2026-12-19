package com.marketplace.inventory;

import com.marketplace.common.security.ServiceToken;
import io.micrometer.observation.ObservationRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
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
            ClientRegistrationRepository registrations, OAuth2AuthorizedClientService authorizedClients,
            ObservationRegistry observations) {
        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        requestFactory.setReadTimeout(readTimeout);

        var restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .observationRegistry(observations)
                .requestInterceptor(ServiceToken.interceptor(REGISTRATION, registrations, authorizedClients, observations))
                .build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient)).build()
                .createClient(CatalogClient.class);
    }
}
