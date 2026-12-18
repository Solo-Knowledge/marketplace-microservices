package com.marketplace.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class ApiExceptionHandlerTests {

    private final MockMvcTester mvc = MockMvcTester.of(List.of(new FailingController()),
            builder -> builder.setControllerAdvice(new ApiExceptionHandler()).build());

    @Test
    void unexpectedException_returns500ProblemWithoutInternals() {
        var result = mvc.get().uri("/boom").exchange();

        assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                .hasContentTypeCompatibleWith(APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyText().doesNotContain("secret internals", "IllegalStateException");
    }

    @RestController
    static class FailingController {

        @GetMapping("/boom")
        String boom() {
            throw new IllegalStateException("secret internals");
        }
    }
}
