package com.marketplace.order.remote;

/** Every way a charge can end, including the payment service not answering. */
public sealed interface ChargeOutcome {

    record Succeeded() implements ChargeOutcome {
    }

    record Declined(String reason) implements ChargeOutcome {
    }

    /**
     * No usable answer. The charge may still have gone through on the other side (scenario M1):
     * phase 3 keeps that inconsistency on purpose, phase 4 resolves it.
     */
    record Unavailable() implements ChargeOutcome {
    }
}
