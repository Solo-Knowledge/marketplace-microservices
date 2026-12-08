package com.marketplace.web.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Sign-in through Keycloak and role checks by URL. These checks only keep people on the pages of
 * their role; the API still decides what each user may do.
 */
@Configuration
class WebSecurityConfig {

    static final String BUYER = "BUYER";
    static final String SELLER = "SELLER";

    @Bean
    SecurityFilterChain webSecurity(HttpSecurity http, ClientRegistrationRepository registrations) {
        var logoutHandler = new OidcClientInitiatedLogoutSuccessHandler(registrations);
        // Back to this app after Keycloak ends its session; "/" then starts a new login.
        logoutHandler.setPostLogoutRedirectUri("{baseUrl}");

        http
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/vendor/**", "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/products/**", "/cart/**", "/checkout/**", "/orders/**").hasRole(BUYER)
                        .requestMatchers("/seller/**").hasRole(SELLER)
                        .anyRequest().authenticated())
                .oauth2Login(login -> login
                        .userInfoEndpoint(userInfo -> userInfo.userAuthoritiesMapper(new KeycloakRoleMapper())))
                .logout(logout -> logout.logoutSuccessHandler(logoutHandler));
        return http.build();
    }
}
