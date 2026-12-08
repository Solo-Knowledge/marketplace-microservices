package com.marketplace.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.setPath;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.filter.CircuitBreakerFilterFunctions.circuitBreaker;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.path;

import java.net.http.HttpTimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Routes are tried in the order declared here. Nothing matches {@code /internal/**}: those
 * endpoints are for service-to-service calls only, so from outside they do not exist (404).
 */
@Configuration(proxyBeanMethods = false)
class Routes {

    static final String INVENTORY_BREAKER = "inventory";

    @Bean
    RouterFunction<ServerResponse> inventoryRoute(InventoryProxy inventoryProxy,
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

    @Bean
    RouterFunction<ServerResponse> monolithRoute(@Value("${marketplace.gateway.monolith.url}") String monolithUrl) {
        return route("monolith")
                .route(path("/api/**"), http())
                .before(uri(monolithUrl))
                .onError(ResourceAccessException.class, Routes::upstreamFailed)
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> apiDocsRoutes(@Value("${marketplace.gateway.monolith.url}") String monolithUrl,
            @Value("${marketplace.gateway.inventory.url}") String inventoryUrl) {
        return route("monolith-api-docs")
                .route(path("/v3/api-docs/monolith"), http())
                .before(uri(monolithUrl))
                .before(setPath("/v3/api-docs"))
                .build()
                .and(route("inventory-api-docs")
                        .route(path("/v3/api-docs/inventory"), http())
                        .before(uri(inventoryUrl))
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
