package com.marketplace.payment;

/** What the wallet said about one debit. */
sealed interface WalletAnswer {

    record Succeeded() implements WalletAnswer {
    }

    record InsufficientFunds() implements WalletAnswer {
    }
}
