package com.marketplace.web.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The API answered with an error. {@code detail} comes from its ProblemDetail, and
 * {@code fieldErrors} lists failed validations as {@code "field: message"}. {@code code} is the
 * ProblemDetail's machine-readable {@code code} property when the API sends one (e.g. {@code SOLD_OUT}).
 */
public class ApiException extends RuntimeException {

    /** Shown instead of the detail when the gateway's rate limit refused the request (429). */
    public static final String TOO_FAST = "Bạn thao tác quá nhanh, thử lại sau vài giây.";

    private final int status;
    private final String detail;
    private final List<String> fieldErrors;
    private final @Nullable String code;

    public ApiException(int status, String detail, List<String> fieldErrors) {
        this(status, detail, fieldErrors, null);
    }

    public ApiException(int status, String detail, List<String> fieldErrors, @Nullable String code) {
        super("API error " + status + (code == null ? "" : " " + code) + ": " + detail);
        this.status = status;
        this.detail = detail;
        this.fieldErrors = List.copyOf(fieldErrors);
        this.code = code;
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

    public @Nullable String code() {
        return code;
    }

    /**
     * The API refused what the user entered (400 invalid, 409 conflict, 422 not possible now). Form
     * pages show these next to the form; everything else goes to {@code ApiErrorAdvice}.
     */
    public boolean isRejectedInput() {
        return status == 400 || status == 409 || status == 422;
    }

    public boolean isRateLimited() {
        return status == 429;
    }

    /** What to show the user: the detail, followed by each field error. */
    public String userMessage() {
        if (fieldErrors.isEmpty()) {
            return detail;
        }
        return detail + " " + String.join("; ", fieldErrors);
    }
}
