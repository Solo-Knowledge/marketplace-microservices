package com.marketplace.web.security;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.util.matcher.RequestHeaderRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Sign-in through Keycloak and role checks by URL. These checks only keep people on the pages of
 * their role; the API still decides what each user may do.
 */
@Configuration
class WebSecurityConfig {

    static final String BUYER = "BUYER";
    static final String SELLER = "SELLER";
    static final String LOGIN = "/oauth2/authorization/" + KeycloakClientRegistrationConfig.REGISTRATION_ID;

    private static final RequestMatcher HTMX = new RequestHeaderRequestMatcher("HX-Request");

    @Bean
    SecurityFilterChain webSecurity(HttpSecurity http, ClientRegistrationRepository registrations) {
        var logoutHandler = new OidcClientInitiatedLogoutSuccessHandler(registrations);
        // Back to this app after Keycloak ends its session; "/" then starts a new login.
        logoutHandler.setPostLogoutRedirectUri("{baseUrl}");

        http
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/vendor/**", "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/products/**", "/cart/**", "/checkout/**", "/orders/**",
                                "/flash-sales/**").hasRole(BUYER)
                        .requestMatchers("/seller/**").hasRole(SELLER)
                        .anyRequest().authenticated())
                // When the session lapses under an open page, its HTMX requests can neither follow a
                // redirect to Keycloak nor pass the CSRF check: have HTMX load the login page instead.
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(htmxAwareLogin())
                        .accessDeniedHandler(htmxAwareAccessDenied()))
                .oauth2Login(login -> login
                        .userInfoEndpoint(userInfo -> userInfo.userAuthoritiesMapper(new KeycloakRoleMapper())))
                .logout(logout -> logout.logoutSuccessHandler(logoutHandler));
        return http.build();
    }

    /** Plain requests are redirected to the Keycloak login; HTMX requests are told to navigate there. */
    private static AuthenticationEntryPoint htmxAwareLogin() {
        var redirect = new LoginUrlAuthenticationEntryPoint(LOGIN);
        return (request, response, ex) -> {
            if (HTMX.matches(request)) {
                signInAgain(response);
            } else {
                redirect.commence(request, response, ex);
            }
        };
    }

    private static AccessDeniedHandler htmxAwareAccessDenied() {
        var fallback = new AccessDeniedHandlerImpl();
        return (request, response, ex) -> {
            if (ex instanceof CsrfException && HTMX.matches(request)) {
                signInAgain(response);
            } else {
                fallback.handle(request, response, ex);
            }
        };
    }

    private static void signInAgain(HttpServletResponse response) {
        response.setHeader("HX-Redirect", LOGIN);
        response.setStatus(HttpServletResponse.SC_OK);
    }
}
