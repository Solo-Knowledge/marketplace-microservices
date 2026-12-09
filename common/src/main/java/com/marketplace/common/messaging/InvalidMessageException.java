package com.marketplace.common.messaging;

/** A message that can never be processed (broken headers or payload). It goes to the dead-letter topic at once. */
public class InvalidMessageException extends RuntimeException {

    public InvalidMessageException(String message) {
        super(message);
    }

    public InvalidMessageException(String message, Throwable cause) {
        super(message, cause);
    }
}
