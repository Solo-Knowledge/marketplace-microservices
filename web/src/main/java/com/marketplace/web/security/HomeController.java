package com.marketplace.web.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

/** Sends each user to the start page of their role. */
@Controller
class HomeController {

    @GetMapping("/")
    String home(Authentication authentication) {
        if (hasRole(authentication, WebSecurityConfig.SELLER)) {
            return "redirect:/seller/shops";
        }
        if (hasRole(authentication, WebSecurityConfig.BUYER)) {
            return "redirect:/products";
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account has neither the buyer nor the seller role");
    }

    private static boolean hasRole(Authentication authentication, String role) {
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> ("ROLE_" + role).equals(authority.getAuthority()));
    }
}
