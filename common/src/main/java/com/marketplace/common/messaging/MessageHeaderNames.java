package com.marketplace.common.messaging;

/** Kafka header names carried by every message. */
public final class MessageHeaderNames {

    /** UUID of the outbox row; consumers use it for idempotent processing. */
    public static final String MESSAGE_ID = "message-id";
    /** Name of the message type. */
    public static final String MESSAGE_TYPE = "message-type";

    private MessageHeaderNames() {
    }
}
