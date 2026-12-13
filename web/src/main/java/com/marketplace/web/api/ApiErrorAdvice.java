package com.marketplace.web.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.ModelAndView;

/**
 * Turns API failures into something the user can act on.
 * <ul>
 * <li>HTMX request: an alert swapped into {@code #alerts}, with HTTP 200 so HTMX applies it.</li>
 * <li>Plain request: the {@code error/api} page with the API's status.</li>
 * <li>The API rejects the token (401), or it cannot be refreshed: sign in again.</li>
 * <li>The API cannot be reached: 503 with a "try again later" message.</li>
 * <li>The gateway's rate limit (429): a "slow down" message instead of the API's detail.</li>
 * </ul>
 */
@ControllerAdvice
class ApiErrorAdvice {

    static final String LOGIN = "/oauth2/authorization/keycloak";
    static final String UNREACHABLE = "Không kết nối được hệ thống, thử lại sau";

    @ExceptionHandler(ApiException.class)
    ModelAndView apiError(ApiException ex, HttpServletRequest request, HttpServletResponse response) {
        if (ex.status() == HttpStatus.UNAUTHORIZED.value()) {
            return signInAgain(request, response);
        }
        String message = ex.isRateLimited() ? ApiException.TOO_FAST : ex.userMessage();
        return show(message, HttpStatus.valueOf(ex.status()), request, response);
    }

    @ExceptionHandler(OAuth2AuthorizationException.class)
    ModelAndView tokenUnavailable(HttpServletRequest request, HttpServletResponse response) {
        return signInAgain(request, response);
    }

    @ExceptionHandler(ResourceAccessException.class)
    ModelAndView unreachable(HttpServletRequest request, HttpServletResponse response) {
        return show(UNREACHABLE, HttpStatus.SERVICE_UNAVAILABLE, request, response);
    }

    private static ModelAndView show(String message, HttpStatus status, HttpServletRequest request,
            HttpServletResponse response) {
        if (isHtmx(request)) {
            response.setHeader("HX-Retarget", "#alerts");
            response.setHeader("HX-Reswap", "innerHTML");
            // Otherwise an hx-select on the triggering element (e.g. checkout's "#page") would pick
            // nothing out of the alert and leave #alerts empty.
            response.setHeader("HX-Reselect", "unset");
            ModelAndView alert = new ModelAndView("fragments/alert :: alert");
            alert.addObject("message", message);
            alert.addObject("error", true);
            alert.setStatus(HttpStatus.OK);
            return alert;
        }
        ModelAndView page = new ModelAndView("error/api");
        page.addObject("message", message);
        page.addObject("status", status.value());
        page.setStatus(status);
        return page;
    }

    private static ModelAndView signInAgain(HttpServletRequest request, HttpServletResponse response) {
        if (isHtmx(request)) {
            response.setHeader("HX-Redirect", LOGIN);
            ModelAndView empty = new ModelAndView("fragments/alert :: empty");
            empty.setStatus(HttpStatus.OK);
            return empty;
        }
        return new ModelAndView("redirect:" + LOGIN);
    }

    static boolean isHtmx(HttpServletRequest request) {
        return request.getHeader("HX-Request") != null;
    }
}
