package com.marketplace.payment;

import java.net.http.HttpClient;
import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * The HTTP service group for the wallet provider; base URL, timeouts and API key come from
 * {@code spring.http.serviceclient.wallet.*}.
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "wallet", types = WalletClient.class)
class WalletClientConfig {

    /**
     * The JDK client otherwise offers a cleartext HTTP/2 upgrade on every request, and a server that
     * mishandles it on a POST loses the body (WireMock's Jetty resets the stream).
     */
    @Bean
    ClientHttpRequestFactoryBuilderCustomizer<JdkClientHttpRequestFactoryBuilder> http11Only() {
        return builder -> builder.withHttpClientCustomizer(client -> client.version(HttpClient.Version.HTTP_1_1));
    }
}
