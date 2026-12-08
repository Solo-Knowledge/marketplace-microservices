package com.marketplace.order.remote;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The order module's own view of the inventory and payment APIs: only the fields it reads or sends.
 * Unknown fields in responses are ignored, so the services can add fields without breaking us.
 */
final class RemoteDtos {

    private RemoteDtos() {
    }

    record ReserveRequest(UUID orderId, List<Line> lines) {
    }

    record Line(UUID productId, int quantity) {
    }

    record ReserveResponse(String status, @Nullable List<UUID> shortOf) {
    }

    record ChargeRequest(UUID orderId, String buyerId, BigDecimal amount) {
    }

    record ChargeResponse(@Nullable UUID paymentId, String status, @Nullable String declineReason) {
    }
}
