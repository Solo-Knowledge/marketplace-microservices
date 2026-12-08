package com.marketplace.payment;

import java.util.UUID;

/** A declined card is an expected outcome, so it is a value rather than an exception. */
public sealed interface PaymentResult {

    record Succeeded(UUID paymentId) implements PaymentResult {
    }

    record Declined(UUID paymentId, String reason) implements PaymentResult {
    }
}
