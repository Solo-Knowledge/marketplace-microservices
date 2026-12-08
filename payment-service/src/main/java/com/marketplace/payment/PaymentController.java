package com.marketplace.payment;

import com.marketplace.common.error.ConflictException;
import com.marketplace.payment.PaymentDtos.ChargeRequest;
import com.marketplace.payment.PaymentDtos.ChargeResponse;
import jakarta.validation.Valid;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Called by the order module only (role {@code service}); the buyer comes in the body, not the token. */
@RestController
class PaymentController {

    private final PaymentService payments;

    PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PostMapping("/internal/payments")
    ChargeResponse charge(@Valid @RequestBody ChargeRequest request) {
        try {
            return ChargeResponse.from(payments.charge(request.orderId(), request.buyerId(), request.amount()));
        } catch (DataIntegrityViolationException e) {
            // The only constraint the request can still break after validation is one payment per order.
            throw new ConflictException("Order %s was already charged".formatted(request.orderId()));
        }
    }
}
