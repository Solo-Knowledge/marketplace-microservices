package com.marketplace.gateway;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Limits checkout, Buy now and pay: one bucket per buyer ({@code sub}) shared by all three. Everything else,
 * and requests without a readable bearer token, pass untouched.
 */
@Component
@ConditionalOnProperty(name = "marketplace.gateway.rate-limit.enabled", havingValue = "true", matchIfMissing = true)
class RateLimitFilter implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    static final String DETAIL = "Too many requests, try again in a few seconds";

    private static final List<PathPattern> LIMITED = List.of("/api/checkout", "/api/flash-sales/*/orders",
            "/api/orders/*/pay").stream().map(PathPatternParser.defaultInstance::parse).toList();

    private final RateLimiter limiter;

    RateLimitFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> next) throws Exception {
        if (!isLimited(request)) {
            return next.handle(request);
        }
        var sub = BearerSubject.of(request);
        if (sub.isEmpty()) {
            return next.handle(request);
        }
        var decision = limiter.tryAcquire(sub.get());
        return decision.allowed() ? next.handle(request) : tooManyRequests(request, decision.retryAfter());
    }

    private static boolean isLimited(ServerRequest request) {
        if (!HttpMethod.POST.equals(request.method())) {
            return false;
        }
        var path = request.requestPath().pathWithinApplication();
        return LIMITED.stream().anyMatch(pattern -> pattern.matches(path));
    }

    private static ServerResponse tooManyRequests(ServerRequest request, Duration retryAfter) {
        long seconds = Math.max(1, (retryAfter.toMillis() + 999) / 1000);
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, DETAIL);
        problem.setInstance(URI.create(request.path()));
        return ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(seconds))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
