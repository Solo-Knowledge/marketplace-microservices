package com.marketplace.common.error;

/** The request is well formed but cannot be carried out as things stand. */
public class UnprocessableException extends RuntimeException {

    public UnprocessableException(String detail) {
        super(detail);
    }
}
