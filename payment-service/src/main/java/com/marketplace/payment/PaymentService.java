package com.marketplace.payment;

import com.marketplace.payment.PaymentResult.Declined;
import com.marketplace.payment.PaymentResult.Succeeded;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentService {

    private final PaymentRepository payments;
    private final FakePaymentGateway gateway;

    PaymentService(PaymentRepository payments, FakePaymentGateway gateway) {
        this.payments = payments;
        this.gateway = gateway;
    }

    /**
     * Charges once per order and records the attempt. Not idempotent on purpose: a second charge for
     * the same order fails on the unique constraint (phase 5 adds idempotency keys).
     */
    @Transactional
    public PaymentResult charge(UUID orderId, String buyerId, BigDecimal amount) {
        String declineReason = gateway.declineReason(amount).orElse(null);
        // Flush so a second charge for the same order fails here, not at commit.
        Payment payment = payments.saveAndFlush(new Payment(orderId, buyerId, amount, declineReason));
        return declineReason == null
                ? new Succeeded(payment.getId())
                : new Declined(payment.getId(), declineReason);
    }
}
