package com.marketplace.payment;

import java.math.BigDecimal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

/** The wallet provider's debit endpoint; base URL, timeouts and API key come from {@code spring.http.serviceclient.wallet.*}. */
interface WalletClient {

    record DebitRequest(String merchantTxnId, BigDecimal amount) {
    }

    record DebitAnswer(String merchantTxnId, String status) {
    }

    @PostExchange("/wallets/{buyerId}/debits")
    DebitAnswer debit(@PathVariable String buyerId, @RequestBody DebitRequest body);
}
