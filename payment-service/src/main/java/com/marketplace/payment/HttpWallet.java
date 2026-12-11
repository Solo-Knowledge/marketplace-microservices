package com.marketplace.payment;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

/**
 * Debits through the wallet provider, with the attempt id as {@code merchantTxnId}. Only an answer the
 * wallet really gave comes back; a timeout, a lost connection, a 5xx, a 401 or a body that cannot be read
 * is thrown, so the runner asks again with the same id.
 */
@Component
class HttpWallet implements Wallet {

    private final WalletClient client;

    HttpWallet(WalletClient client) {
        this.client = client;
    }

    @Override
    public WalletAnswer debit(String buyerId, UUID merchantTxnId, BigDecimal amount) {
        WalletClient.DebitAnswer answer;
        try {
            answer = client.debit(buyerId, new WalletClient.DebitRequest(merchantTxnId.toString(), amount));
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().isSameCodeAs(HttpStatus.UNAUTHORIZED)) {
                throw e; // our key is wrong: nothing was debited, and fixing it must not need a new attempt
            }
            return new WalletAnswer.Rejected("HTTP " + e.getStatusCode().value());
        }
        if (answer == null) {
            throw new IllegalStateException("The wallet answered " + merchantTxnId + " with an empty body");
        }
        return switch (answer.status()) {
            case "SUCCEEDED" -> new WalletAnswer.Succeeded();
            case "INSUFFICIENT_FUNDS" -> new WalletAnswer.InsufficientFunds();
            case null, default -> new WalletAnswer.Rejected("UNKNOWN_STATUS " + answer.status());
        };
    }
}
