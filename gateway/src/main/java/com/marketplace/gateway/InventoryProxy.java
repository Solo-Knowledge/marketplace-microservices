package com.marketplace.gateway;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.RequestHttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.ResponseHttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchangeHandlerFunction;
import org.springframework.cloud.gateway.server.mvc.handler.RestClientProxyExchange;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Proxies the inventory route with its own HTTP client and read timeout. Gateway Server Web MVC only
 * has one global client timeout, which has to stay long enough for checkout on the monolith route.
 * Deliberately not a {@link ProxyExchangeHandlerFunction} bean: the gateway looks that type up by
 * class for every other route.
 */
@Component
class InventoryProxy implements HandlerFunction<ServerResponse>, ApplicationListener<ContextRefreshedEvent> {

    private final ProxyExchangeHandlerFunction delegate;

    InventoryProxy(RestClient.Builder restClients, GatewayMvcProperties properties,
            ObjectProvider<RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<ResponseHttpHeadersFilter> responseFilters,
            @Value("${marketplace.gateway.inventory.connect-timeout:1s}") Duration connectTimeout,
            @Value("${marketplace.gateway.inventory.read-timeout}") Duration readTimeout) {
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build());
        requestFactory.setReadTimeout(readTimeout);
        RestClient restClient = restClients.clone().requestFactory(requestFactory).build();
        this.delegate = new ProxyExchangeHandlerFunction(new RestClientProxyExchange(restClient, properties),
                requestFilters, responseFilters);
    }

    @Override
    public ServerResponse handle(ServerRequest request) throws Exception {
        return delegate.handle(request);
    }

    // The delegate collects the header filters when the context is ready.
    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        delegate.onApplicationEvent(event);
    }
}
