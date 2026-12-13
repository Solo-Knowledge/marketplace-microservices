package com.marketplace.gateway;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.function.ServerRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code sub} of the bearer token, read from the JWT payload <b>without checking the signature</b>.
 * The gateway does not authenticate: the services behind it do. Good enough to key a rate limit on, never
 * to trust for anything else.
 */
final class BearerSubject {

    private static final String PREFIX = "Bearer ";
    // Keeps a made-up token from turning into a huge Redis key.
    private static final int MAX_SUB_LENGTH = 255;

    private BearerSubject() {
    }

    /** Empty when there is no bearer token or it cannot be read; the service then answers 401. */
    static Optional<String> of(ServerRequest request) {
        String authorization = request.headers().firstHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return Optional.empty();
        }
        String[] parts = authorization.substring(PREFIX.length()).trim().split("\\.", -1);
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode sub = JsonMapper.shared().readTree(new String(payload, StandardCharsets.UTF_8)).get("sub");
            if (sub == null || !sub.isString()) {
                return Optional.empty();
            }
            String value = sub.asString();
            return value.isBlank() || value.length() > MAX_SUB_LENGTH ? Optional.empty() : Optional.of(value);
        } catch (IllegalArgumentException | JacksonException ex) {
            return Optional.empty();
        }
    }
}
