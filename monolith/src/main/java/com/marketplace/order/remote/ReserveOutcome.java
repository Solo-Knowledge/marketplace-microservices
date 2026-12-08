package com.marketplace.order.remote;

import java.util.List;
import java.util.UUID;

/** Every way a reservation can end, including the inventory service not answering. */
public sealed interface ReserveOutcome {

    record Reserved() implements ReserveOutcome {
    }

    record Insufficient(List<UUID> productIds) implements ReserveOutcome {
    }

    /** Other orders kept winning the race for the same stock. */
    record Contended() implements ReserveOutcome {
    }

    /** No usable answer: timeout, refused connection, server error or an open circuit breaker. */
    record Unavailable() implements ReserveOutcome {
    }
}
