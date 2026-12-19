package com.marketplace.shipping;

import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import com.marketplace.common.tracing.TraceContexts;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves due shipments forward: SCHEDULED to IN_TRANSIT (with a tracking code), IN_TRANSIT to DELIVERED.
 * Each shipment is one transaction: lock it (SKIP LOCKED, so a second runner takes other rows), change its
 * status conditionally, and append the outbox message.
 */
@Component
class ShipmentJob {

    private static final int BATCH = 50;

    record ShipmentDispatched(UUID orderId, String trackingCode) {
    }

    record ShipmentDelivered(UUID orderId, String trackingCode) {
    }

    private final ShipmentRepository shipments;
    private final Outbox outbox;
    private final TraceContexts traces;
    private final TransactionTemplate tx;
    private final double deliveryDelaySeconds;

    ShipmentJob(ShipmentRepository shipments, Outbox outbox, TraceContexts traces,
                PlatformTransactionManager txManager,
                @Value("${marketplace.shipping.delivery-delay}") Duration deliveryDelay) {
        this.shipments = shipments;
        this.outbox = outbox;
        this.traces = traces;
        this.tx = new TransactionTemplate(txManager);
        this.deliveryDelaySeconds = deliveryDelay.toMillis() / 1000.0;
    }

    /** @return how many shipments changed status */
    @Scheduled(fixedDelayString = "${marketplace.shipping.poll-interval}")
    int runDue() {
        int moved = 0;
        for (int i = 0; i < BATCH; i++) {
            Boolean advanced = tx.execute(status -> advanceNext());
            if (advanced == null || !advanced) {
                break;
            }
            moved++;
        }
        return moved;
    }

    private boolean advanceNext() {
        Shipment shipment = shipments.lockNextDue().orElse(null);
        if (shipment == null) {
            return false;
        }
        // Still in the transaction that locked the row: the messages join the trace of the order.
        traces.continueIn(shipment.getTraceContext(), "advance shipment", () -> advance(shipment));
        return true;
    }

    private void advance(Shipment shipment) {
        UUID orderId = shipment.getOrderId();
        String key = orderId.toString();
        if (Shipment.SCHEDULED.equals(shipment.getStatus())) {
            String code = trackingCode();
            if (shipments.markDispatched(orderId, code, deliveryDelaySeconds) == 1) {
                outbox.append(Topics.SHIPPING_EVENTS, key, "ShipmentDispatched", new ShipmentDispatched(orderId, code));
            }
        } else if (shipments.markDelivered(orderId) == 1) {
            outbox.append(Topics.SHIPPING_EVENTS, key, "ShipmentDelivered",
                    new ShipmentDelivered(orderId, shipment.getTrackingCode()));
        }
    }

    private static String trackingCode() {
        return "MP" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
    }
}
