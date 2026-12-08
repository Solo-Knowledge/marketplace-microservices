package com.marketplace.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects paths that a backend could resolve differently from the gateway. Routes match the raw
 * request path, so {@code /api/../internal/x} matches {@code /api/**} here, while the backend's
 * server normalizes it to {@code /internal/x}: forwarding it would reach an internal endpoint.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class AmbiguousPathFilter extends OncePerRequestFilter {

    // Encoded dot, slash and backslash, and path parameters.
    private static final List<String> FORBIDDEN = List.of("%2e", "%2f", "%5c", "\\", ";");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isAmbiguous(request.getRequestURI())) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write("{\"title\":\"Bad Request\",\"status\":400,"
                    + "\"detail\":\"The path contains dot segments or encoded separators\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    static boolean isAmbiguous(String rawPath) {
        String path = rawPath.toLowerCase(Locale.ROOT);
        if (FORBIDDEN.stream().anyMatch(path::contains)) {
            return true;
        }
        for (String segment : path.split("/", -1)) {
            if (segment.equals("..") || segment.equals(".")) {
                return true;
            }
        }
        return false;
    }
}
