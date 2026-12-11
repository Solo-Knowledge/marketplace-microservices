package com.marketplace.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/wallets/{buyerId}")
public class WalletController {

    record DebitRequest(
            @NotBlank @Size(max = 64) String merchantTxnId,
            @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount) {
    }

    record TopUpRequest(@NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount) {
    }

    record BalanceResponse(BigDecimal balance) {
    }

    private final Wallets wallets;

    public WalletController(Wallets wallets) {
        this.wallets = wallets;
    }

    @PostMapping("/debits")
    Wallets.DebitResult debit(@PathVariable @NotBlank @Size(max = 64) String buyerId,
            @Valid @RequestBody DebitRequest request) {
        return wallets.debit(buyerId, request.merchantTxnId(), request.amount());
    }

    @PostMapping("/top-ups")
    BalanceResponse topUp(@PathVariable @NotBlank @Size(max = 64) String buyerId,
            @Valid @RequestBody TopUpRequest request) {
        return new BalanceResponse(wallets.topUp(buyerId, request.amount()));
    }

    @GetMapping
    BalanceResponse balance(@PathVariable @NotBlank @Size(max = 64) String buyerId) {
        return new BalanceResponse(wallets.balance(buyerId));
    }
}
