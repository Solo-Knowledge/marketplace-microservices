package com.marketplace.order.remote;

import com.marketplace.order.remote.RemoteDtos.ChargeRequest;
import com.marketplace.order.remote.RemoteDtos.ChargeResponse;
import java.math.BigDecimal;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Calls the payment service and turns every answer, or the lack of one, into a value. */
@Component
public class RemotePayment {

    private static final Logger log = LoggerFactory.getLogger(RemotePayment.class);

    private final PaymentClient client;
    private final ResilientCalls calls;

    RemotePayment(PaymentClient client, ResilientCalls calls) {
        this.client = client;
        this.calls = calls;
    }

    /**
     * Charges the buyer once. Never retried: the payment service is not idempotent, so a 409 for a
     * repeated order means "already charged, result unknown here" and is reported as unavailable.
     */
    public ChargeOutcome charge(UUID orderId, String buyerId, BigDecimal amount) {
        try {
            ChargeResponse response = calls.once(ResilientCalls.PAYMENT,
                    () -> client.charge(new ChargeRequest(orderId, buyerId, amount)));
            return switch (response.status()) {
                case "SUCCEEDED" -> new ChargeOutcome.Succeeded();
                case "DECLINED" -> new ChargeOutcome.Declined(
                        response.declineReason() == null ? "Declined" : response.declineReason());
                default -> {
                    log.warn("Charge for order {}: unknown status {}", orderId, response.status());
                    yield new ChargeOutcome.Unavailable();
                }
            };
        } catch (RuntimeException ex) {
            log.warn("Charge for order {} failed, outcome unknown: {}", orderId, ex.toString());
            return new ChargeOutcome.Unavailable();
        }
    }
}
