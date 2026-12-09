package com.marketplace.common.messaging;

/** A failure that is expected to go away by itself. The message is retried without limit, with growing delays. */
public class TransientFailureException extends RuntimeException {

    public TransientFailureException(String message) {
        super(message);
    }

    public TransientFailureException(String message, Throwable cause) {
        super(message, cause);
    }
}
