package com.marketplace.web.api;

import java.util.List;

/**
 * The API answered with an error. {@code detail} comes from its ProblemDetail, and
 * {@code fieldErrors} lists failed validations as {@code "field: message"}.
 */
public class ApiException extends RuntimeException {

    private final int status;
    private final String detail;
    private final List<String> fieldErrors;

    public ApiException(int status, String detail, List<String> fieldErrors) {
        super("API error " + status + ": " + detail);
        this.status = status;
        this.detail = detail;
        this.fieldErrors = List.copyOf(fieldErrors);
    }

    public int status() {
        return status;
    }

    public String detail() {
        return detail;
    }

    public List<String> fieldErrors() {
        return fieldErrors;
    }

    /**
     * The API refused what the user entered (400 invalid, 409 conflict, 422 not possible now). Form
     * pages show these next to the form; everything else goes to {@code ApiErrorAdvice}.
     */
    public boolean isRejectedInput() {
        return status == 400 || status == 409 || status == 422;
    }

    /** What to show the user: the detail, followed by each field error. */
    public String userMessage() {
        if (fieldErrors.isEmpty()) {
            return detail;
        }
        return detail + " " + String.join("; ", fieldErrors);
    }
}
