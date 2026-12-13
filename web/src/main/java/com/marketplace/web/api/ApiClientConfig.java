package com.marketplace.web.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The client for the marketplace API. Each call carries the signed-in user's access token,
 * refreshed by the authorized-client manager when it has expired (token relay).
 */
@Configuration
class ApiClientConfig {

    @Bean
    MarketplaceApi marketplaceApi(RestClient.Builder builder, @Value("${marketplace.api-url}") String apiUrl,
            OAuth2AuthorizedClientManager authorizedClientManager, JsonMapper jsonMapper) {
        var tokenRelay = new OAuth2ClientHttpRequestInterceptor(authorizedClientManager);
        tokenRelay.setClientRegistrationIdResolver(request -> {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            return authentication instanceof OAuth2AuthenticationToken token
                    ? token.getAuthorizedClientRegistrationId()
                    : null;
        });

        RestClient restClient = builder
                .baseUrl(apiUrl)
                .requestInterceptor(tokenRelay)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    throw toApiException(response, jsonMapper);
                })
                .build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient)).build()
                .createClient(MarketplaceApi.class);
    }

    static ApiException toApiException(ClientHttpResponse response, JsonMapper jsonMapper) throws IOException {
        int status = response.getStatusCode().value();
        String fallback = "Hệ thống trả lỗi HTTP " + status;
        JsonNode problem;
        try {
            problem = jsonMapper.readTree(response.getBody());
        } catch (RuntimeException notJson) {
            return new ApiException(status, fallback, List.of());
        }
        String detail = problem.path("detail").asString(fallback);
        List<String> fieldErrors = new ArrayList<>();
        for (JsonNode error : problem.path("errors")) {
            fieldErrors.add(error.path("field").asString("") + ": " + error.path("message").asString(""));
        }
        String code = problem.path("code").asString("");
        return new ApiException(status, detail.isBlank() ? fallback : detail, fieldErrors,
                code.isBlank() ? null : code);
    }
}
