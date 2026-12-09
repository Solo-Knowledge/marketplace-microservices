package com.marketplace.payment;

import java.math.BigDecimal;
import java.util.UUID;

interface Wallet {

    /** Debits the buyer. Asking again with the same {@code merchantTxnId} must not debit twice. */
    WalletAnswer debit(String buyerId, UUID merchantTxnId, BigDecimal amount);
}
