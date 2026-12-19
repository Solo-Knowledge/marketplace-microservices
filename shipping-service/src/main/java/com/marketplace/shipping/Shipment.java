package com.marketplace.shipping;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Entity
@Table(name = "shipments")
class Shipment {

    static final String SCHEDULED = "SCHEDULED";
    static final String IN_TRANSIT = "IN_TRANSIT";
    static final String DELIVERED = "DELIVERED";

    @Id
    private UUID orderId;

    private String status;

    private String trackingCode;

    private Instant dispatchAt;

    private Instant deliverAt;

    private Instant createdAt;

    private Instant updatedAt;

    private @Nullable String traceContext;

    protected Shipment() {
    }

    UUID getOrderId() {
        return orderId;
    }

    String getStatus() {
        return status;
    }

    String getTrackingCode() {
        return trackingCode;
    }

    @Nullable String getTraceContext() {
        return traceContext;
    }
}
