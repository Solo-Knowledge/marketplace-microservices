package com.marketplace.inventory;

import java.util.List;
import java.util.UUID;

/** Running short is an expected outcome, so it is a value rather than an exception. */
public sealed interface ReservationResult {

    record Reserved() implements ReservationResult {
    }

    record Insufficient(List<UUID> productIds) implements ReservationResult {
    }

    /** The order was released before this reserve arrived, so nothing is held for it. */
    record Released() implements ReservationResult {
    }
}
