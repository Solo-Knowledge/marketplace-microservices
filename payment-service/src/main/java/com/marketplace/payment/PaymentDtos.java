package com.marketplace.payment;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class PaymentDtos {

    private PaymentDtos() {
    }

    record ChargeRequest(
            @NotNull UUID orderId,
            @NotBlank @Size(max = 64) String buyerId,
            @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount) {
    }

    record ChargeResponse(UUID paymentId, String status, @Nullable String declineReason) {

        static ChargeResponse from(PaymentResult result) {
            return switch (result) {
                case PaymentResult.Succeeded succeeded -> new ChargeResponse(succeeded.paymentId(), "SUCCEEDED", null);
                case PaymentResult.Declined declined ->
                        new ChargeResponse(declined.paymentId(), "DECLINED", declined.reason());
            };
        }
    }
}
