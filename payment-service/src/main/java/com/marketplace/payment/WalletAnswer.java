package com.marketplace.payment;

/** What the wallet said about one debit. */
sealed interface WalletAnswer {

    record Succeeded() implements WalletAnswer {
    }

    record InsufficientFunds() implements WalletAnswer {
    }

    /** An answer that is neither: whether the buyer was debited is unknown, so a person has to look. */
    record Rejected(String detail) implements WalletAnswer {
    }
}
