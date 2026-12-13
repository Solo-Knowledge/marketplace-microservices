package com.marketplace.inventory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Redis does not answer: claiming is unavailable, which the buyer can retry. */
@RestControllerAdvice(assignableTypes = InternalFlashSaleController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class RedisErrorAdvice {

    private static final Logger log = LoggerFactory.getLogger(RedisErrorAdvice.class);

    @ExceptionHandler({DataAccessResourceFailureException.class, QueryTimeoutException.class})
    ProblemDetail redisUnavailable(Exception ex) {
        log.warn("Redis did not answer: {}", ex.toString());
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "The flash sale is unavailable, try again");
    }
}
