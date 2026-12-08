package com.marketplace.payment;

import com.marketplace.payment.PaymentResult.Declined;
import com.marketplace.payment.PaymentResult.Succeeded;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentService implements PaymentApi {

    private final PaymentRepository payments;
    private final FakePaymentGateway gateway;

    PaymentService(PaymentRepository payments, FakePaymentGateway gateway) {
        this.payments = payments;
        this.gateway = gateway;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentResult charge(UUID orderId, String buyerId, BigDecimal amount) {
        String declineReason = gateway.declineReason(amount).orElse(null);
        // Flush so a second charge for the same order fails here, not at some later commit.
        Payment payment = payments.saveAndFlush(new Payment(orderId, buyerId, amount, declineReason));
        return declineReason == null
                ? new Succeeded(payment.getId())
                : new Declined(payment.getId(), declineReason);
    }
}
