package com.marketplace.common.error;

import org.jspecify.annotations.Nullable;

public class ConflictException extends RuntimeException {

    private final @Nullable String code;

    public ConflictException(String detail) {
        this(detail, null);
    }

    /** {@code code} is a stable, machine-readable reason clients can switch on; the response carries it. */
    public ConflictException(String detail, @Nullable String code) {
        super(detail);
        this.code = code;
    }

    public @Nullable String code() {
        return code;
    }
}
