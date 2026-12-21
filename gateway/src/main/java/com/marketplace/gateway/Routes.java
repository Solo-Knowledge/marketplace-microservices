package com.marketplace.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.setPath;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.filter.CircuitBreakerFilterFunctions.circuitBreaker;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.method;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.path;

import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.RequestHttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.ResponseHttpHeadersFilter;
import org.springframework.web.client.RestClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Each route lists the paths its service owns, so any other path is a 404. Nothing matches {@code /internal/**}: those
 * endpoints are for service-to-service calls only, so from outside they do not exist (404).
 */
@Configuration(proxyBeanMethods = false)
class Routes {

    static final String CATALOG_BREAKER = "catalog";
    static final String CART_BREAKER = "cart";
    static final String INVENTORY_BREAKER = "inventory";
    static final String ORDER_BREAKER = "order";
    static final String ORDER_QUERY_BREAKER = "order-query";

    @Bean
    RouteProxy catalogProxy(RestClient.Builder restClients, GatewayMvcProperties properties,
            ObjectProvider<RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<ResponseHttpHeadersFilter> responseFilters,
            @Value("${marketplace.gateway.catalog.connect-timeout:1s}") Duration connectTimeout,
            @Value("${marketplace.gateway.catalog.read-timeout}") Duration readTimeout) {
        return new RouteProxy("catalog", connectTimeout, readTimeout, restClients, properties, requestFilters,
                responseFilters);
    }

    @Bean
    RouteProxy cartProxy(RestClient.Builder restClients, GatewayMvcProperties properties,
            ObjectProvider<RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<ResponseHttpHeadersFilter> responseFilters,
            @Value("${marketplace.gateway.cart.connect-timeout:1s}") Duration connectTimeout,
            @Value("${marketplace.gateway.cart.read-timeout}") Duration readTimeout) {
        return new RouteProxy("cart", connectTimeout, readTimeout, restClients, properties, requestFilters,
                responseFilters);
    }

    @Bean
    RouteProxy inventoryProxy(RestClient.Builder restClients, GatewayMvcProperties properties,
            ObjectProvider<RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<ResponseHttpHeadersFilter> responseFilters,
            @Value("${marketplace.gateway.inventory.connect-timeout:1s}") Duration connectTimeout,
            @Value("${marketplace.gateway.inventory.read-timeout}") Duration readTimeout) {
        return new RouteProxy("inventory", connectTimeout, readTimeout, restClients, properties, requestFilters,
                responseFilters);
    }

    @Bean
    RouteProxy orderProxy(RestClient.Builder restClients, GatewayMvcProperties properties,
            ObjectProvider<RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<ResponseHttpHeadersFilter> responseFilters,
            @Value("${marketplace.gateway.order.connect-timeout:1s}") Duration connectTimeout,
            @Value("${marketplace.gateway.order.read-timeout}") Duration readTimeout) {
        return new RouteProxy("order", connectTimeout, readTimeout, restClients, properties, requestFilters,
                responseFilters);
    }

    @Bean
    RouteProxy orderQueryProxy(RestClient.Builder restClients, GatewayMvcProperties properties,
            ObjectProvider<RequestHttpHeadersFilter> requestFilters,
            ObjectProvider<ResponseHttpHeadersFilter> responseFilters,
            @Value("${marketplace.gateway.order-query.connect-timeout:1s}") Duration connectTimeout,
            @Value("${marketplace.gateway.order-query.read-timeout}") Duration readTimeout) {
        return new RouteProxy("order-query", connectTimeout, readTimeout, restClients, properties, requestFilters,
                responseFilters);
    }

    @Bean
    RouterFunction<ServerResponse> inventoryRoute(RouteProxy inventoryProxy,
            @Value("${marketplace.gateway.inventory.url}") String inventoryUrl,
            @Value("${marketplace.gateway.inventory.breaker-enabled}") boolean breakerEnabled) {
        var builder = route("inventory")
                .route(path("/api/inventory/**"), inventoryProxy)
                .before(uri(inventoryUrl));
        if (breakerEnabled) {
            // Failures and 5xx count against the breaker; while it is open, callers get a fast 503.
            builder.filter(circuitBreaker(config -> config.setId(INVENTORY_BREAKER)
                    .setFallbackUri("forward:/fallback/inventory")
                    .setStatusCodes("500", "502", "503", "504")));
        }
        return builder.onError(ResourceAccessException.class, Routes::upstreamFailed).build();
    }

    // Commands only (POST): reads go to the order-query route. The catalog owns the other /api/seller/shops path.
    @Bean
    RouterFunction<ServerResponse> orderRoute(RouteProxy orderProxy, ObjectProvider<RateLimitFilter> rateLimit,
            @Value("${marketplace.gateway.order.url}") String orderUrl,
            @Value("${marketplace.gateway.order.breaker-enabled}") boolean breakerEnabled) {
        var builder = route("order")
                .route(method(HttpMethod.POST).and(path("/api/checkout", "/api/orders/**",
                        "/api/flash-sales/*/orders")), orderProxy)
                .before(uri(orderUrl));
        // Added first, so it runs outside the breaker: a request turned away never counts as a call.
        rateLimit.ifAvailable(builder::filter);
        if (breakerEnabled) {
            // 503 is left out on purpose: the order service answers it when the catalog is down during
            // checkout, and that must not block pay, cancel or confirm. Connection errors and timeouts
            // arrive as exceptions and always count.
            builder.filter(circuitBreaker(config -> config.setId(ORDER_BREAKER)
                    .setFallbackUri("forward:/fallback/order")
                    .setStatusCodes("502", "504")));
        }
        return builder.onError(ResourceAccessException.class, Routes::upstreamFailed).build();
    }

    // Reads only (GET), with its own breaker so a failing read side never blocks commands. No rate limit on reads.
    @Bean
    RouterFunction<ServerResponse> orderQueryRoute(RouteProxy orderQueryProxy,
            @Value("${marketplace.gateway.order-query.url}") String orderQueryUrl,
            @Value("${marketplace.gateway.order-query.breaker-enabled}") boolean breakerEnabled) {
        var builder = route("order-query")
                .route(method(HttpMethod.GET).and(path("/api/orders", "/api/orders/**", "/api/seller/shops/*/orders",
                        "/api/seller/shops/*/orders/**")), orderQueryProxy)
                .before(uri(orderQueryUrl));
        if (breakerEnabled) {
            // The read side calls no other service, so any 5xx is order-query itself failing.
            builder.filter(circuitBreaker(config -> config.setId(ORDER_QUERY_BREAKER)
                    .setFallbackUri("forward:/fallback/order-query")
                    .setStatusCodes("500", "502", "503", "504")));
        }
        return builder.onError(ResourceAccessException.class, Routes::upstreamFailed).build();
    }

    @Bean
    RouterFunction<ServerResponse> cartRoute(RouteProxy cartProxy,
            @Value("${marketplace.gateway.cart.url}") String cartUrl,
            @Value("${marketplace.gateway.cart.breaker-enabled}") boolean breakerEnabled) {
        var builder = route("cart")
                .route(path("/api/cart", "/api/cart/**"), cartProxy)
                .before(uri(cartUrl));
        if (breakerEnabled) {
            // 503 is left out on purpose: the cart service answers it when the catalog is down while an item
            // is added, and that must not block reading or emptying the cart. Connection errors and timeouts
            // arrive as exceptions and always count.
            builder.filter(circuitBreaker(config -> config.setId(CART_BREAKER)
                    .setFallbackUri("forward:/fallback/cart")
                    .setStatusCodes("502", "504")));
        }
        return builder.onError(ResourceAccessException.class, Routes::upstreamFailed).build();
    }

    @Bean
    RouterFunction<ServerResponse> catalogRoute(RouteProxy catalogProxy,
            @Value("${marketplace.gateway.catalog.url}") String catalogUrl,
            @Value("${marketplace.gateway.catalog.breaker-enabled}") boolean breakerEnabled) {
        var builder = route("catalog")
                .route(path("/api/products", "/api/products/**", "/api/shops", "/api/shops/**", "/api/seller/shops"),
                        catalogProxy)
                .before(uri(catalogUrl));
        if (breakerEnabled) {
            // The catalog calls no other service on these paths, so any 5xx is the catalog itself failing.
            builder.filter(circuitBreaker(config -> config.setId(CATALOG_BREAKER)
                    .setFallbackUri("forward:/fallback/catalog")
                    .setStatusCodes("500", "502", "503", "504")));
        }
        return builder.onError(ResourceAccessException.class, Routes::upstreamFailed).build();
    }

    // Only the API docs still go through the gateway's global client and its GATEWAY_DEFAULT_TIMEOUT.
    @Bean
    RouterFunction<ServerResponse> apiDocsRoutes(@Value("${marketplace.gateway.catalog.url}") String catalogUrl,
            @Value("${marketplace.gateway.inventory.url}") String inventoryUrl,
            @Value("${marketplace.gateway.order.url}") String orderUrl,
            @Value("${marketplace.gateway.order-query.url}") String orderQueryUrl,
            @Value("${marketplace.gateway.cart.url}") String cartUrl) {
        return route("catalog-api-docs")
                .route(path("/v3/api-docs/catalog"), http())
                .before(uri(catalogUrl))
                .before(setPath("/v3/api-docs"))
                .build()
                .and(route("inventory-api-docs")
                        .route(path("/v3/api-docs/inventory"), http())
                        .before(uri(inventoryUrl))
                        .before(setPath("/v3/api-docs"))
                        .build())
                .and(route("order-api-docs")
                        .route(path("/v3/api-docs/order"), http())
                        .before(uri(orderUrl))
                        .before(setPath("/v3/api-docs"))
                        .build())
                .and(route("order-query-api-docs")
                        .route(path("/v3/api-docs/order-query"), http())
                        .before(uri(orderQueryUrl))
                        .before(setPath("/v3/api-docs"))
                        .build())
                .and(route("cart-api-docs")
                        .route(path("/v3/api-docs/cart"), http())
                        .before(uri(cartUrl))
                        .before(setPath("/v3/api-docs"))
                        .build());
    }

    // No breaker (or the breaker is off): a timeout is a 504, anything else a 502.
    private static ServerResponse upstreamFailed(Throwable ex, ServerRequest request) {
        boolean timedOut = ex.getCause() instanceof HttpTimeoutException;
        HttpStatus status = timedOut ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        var problem = ProblemDetail.forStatusAndDetail(status,
                timedOut ? "The service did not answer in time" : "The service could not be reached");
        problem.setInstance(request.uri());
        return ServerResponse.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
