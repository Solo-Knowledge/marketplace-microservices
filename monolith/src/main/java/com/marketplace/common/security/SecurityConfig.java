package com.marketplace.common.security;

import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    private static final String BUYER = "BUYER";
    private static final String SELLER = "SELLER";
    private static final String SERVICE = "SERVICE";

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, ProblemDetailAuthHandlers problems) throws Exception {
        return http
                // Bearer tokens only, no cookies: nothing for CSRF to ride on.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(GET, "/api/shops/**", "/api/products/**").permitAll()
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers(GET, "/v3/api-docs/**").permitAll()
                        // Read-only breaker states, for the K5 script.
                        .requestMatchers(GET, "/actuator/circuitbreakers/**").permitAll()
                        .requestMatchers(POST, "/api/shops/**", "/api/products/**").hasRole(SELLER)
                        .requestMatchers(PUT, "/api/shops/**", "/api/products/**").hasRole(SELLER)
                        .requestMatchers(DELETE, "/api/shops/**", "/api/products/**").hasRole(SELLER)
                        .requestMatchers(POST, "/api/orders/*/confirm").hasRole(SELLER)
                        .requestMatchers(GET, "/api/seller/**").hasRole(SELLER)
                        .requestMatchers("/api/cart/**").hasRole(BUYER)
                        .requestMatchers(POST, "/api/checkout").hasRole(BUYER)
                        .requestMatchers(GET, "/api/orders/**").hasRole(BUYER)
                        .requestMatchers("/internal/**").hasRole(SERVICE)
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .build();
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return converter;
    }
}
