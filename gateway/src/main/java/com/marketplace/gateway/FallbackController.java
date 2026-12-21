package com.marketplace.gateway;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Where a route's circuit breaker sends callers when it will not, or cannot, forward. */
@RestController
class FallbackController {

    @RequestMapping("/fallback/catalog")
    ResponseEntity<ProblemDetail> catalog() {
        return unavailable("The catalog is not responding, try again later");
    }

    @RequestMapping("/fallback/cart")
    ResponseEntity<ProblemDetail> cart() {
        return unavailable("The cart is not responding, try again later");
    }

    @RequestMapping("/fallback/inventory")
    ResponseEntity<ProblemDetail> inventory() {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Inventory is not responding, try again later");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @RequestMapping("/fallback/order")
    ResponseEntity<ProblemDetail> order() {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "The order service is not responding");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @RequestMapping("/fallback/order-query")
    ResponseEntity<ProblemDetail> orderQuery() {
        return unavailable("Orders cannot be shown right now, try again later");
    }

    private static ResponseEntity<ProblemDetail> unavailable(String detail) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, detail);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
