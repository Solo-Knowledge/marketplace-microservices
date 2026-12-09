package com.marketplace.payment;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** An in-process stand-in for the real wallet: it refuses anything above {@value #LIMIT}. */
@Component
class FakeWallet implements Wallet {

    private static final BigDecimal LIMIT = new BigDecimal("10000.00");

    @Override
    public WalletAnswer debit(String buyerId, UUID merchantTxnId, BigDecimal amount) {
        return amount.compareTo(LIMIT) > 0 ? new WalletAnswer.InsufficientFunds() : new WalletAnswer.Succeeded();
    }
}
