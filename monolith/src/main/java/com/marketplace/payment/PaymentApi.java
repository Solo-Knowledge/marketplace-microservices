package com.marketplace.payment;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentApi {

    /**
     * Charges once per order and records the attempt. Joins the caller's transaction and fails
     * without one.
     */
    PaymentResult charge(UUID orderId, String buyerId, BigDecimal amount);
}
