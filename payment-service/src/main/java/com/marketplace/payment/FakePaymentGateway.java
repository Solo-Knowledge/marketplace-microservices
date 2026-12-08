package com.marketplace.payment;

import java.math.BigDecimal;
import java.util.Optional;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/** Stands in for a card processor with one deterministic rule, so failures can be demonstrated. */
@Component
@EnableConfigurationProperties(PaymentProperties.class)
class FakePaymentGateway {

    private final PaymentProperties properties;

    FakePaymentGateway(PaymentProperties properties) {
        this.properties = properties;
    }

    /** Empty when the charge goes through, otherwise the reason it was declined. */
    Optional<String> declineReason(BigDecimal amount) {
        return amount.compareTo(properties.declineAbove()) > 0
                ? Optional.of("Amount exceeds fake card limit")
                : Optional.empty();
    }
}
