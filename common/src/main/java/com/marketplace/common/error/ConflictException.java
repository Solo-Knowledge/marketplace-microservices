package com.marketplace.common.error;

public class ConflictException extends RuntimeException {

    public ConflictException(String detail) {
        super(detail);
    }
}
