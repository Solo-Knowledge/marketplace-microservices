package com.marketplace.order.remote;

import com.marketplace.order.remote.RemoteDtos.Line;
import com.marketplace.order.remote.RemoteDtos.ReserveRequest;
import com.marketplace.order.remote.RemoteDtos.ReserveResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

/**
 * Calls the inventory service and turns every answer, or the lack of one, into a value. Every call is
 * idempotent on the inventory side, so all of them are retried; an open breaker or a full bulkhead
 * counts as "unavailable".
 */
@Component
public class RemoteInventory {

    private static final Logger log = LoggerFactory.getLogger(RemoteInventory.class);

    private final InventoryClient client;
    private final ResilientCalls calls;

    RemoteInventory(InventoryClient client, ResilientCalls calls) {
        this.client = client;
        this.calls = calls;
    }

    /** Reserves the given quantities per product for the order; safe to repeat for the same order. */
    public ReserveOutcome reserve(UUID orderId, Map<UUID, Integer> quantities) {
        List<Line> lines = quantities.entrySet().stream()
                .map(entry -> new Line(entry.getKey(), entry.getValue()))
                .toList();
        try {
            ReserveResponse response = calls.retryable(ResilientCalls.INVENTORY,
                    () -> client.reserve(new ReserveRequest(orderId, lines)));
            return switch (response.status()) {
                case "RESERVED" -> new ReserveOutcome.Reserved();
                case "INSUFFICIENT" -> new ReserveOutcome.Insufficient(
                        response.shortOf() == null ? List.of() : response.shortOf());
                default -> {
                    log.warn("Reserve for order {}: unknown status {}", orderId, response.status());
                    yield new ReserveOutcome.Unavailable();
                }
            };
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().isSameCodeAs(HttpStatus.CONFLICT)) {
                return new ReserveOutcome.Contended();
            }
            log.warn("Reserve for order {} failed: {}", orderId, ex.toString());
            return new ReserveOutcome.Unavailable();
        } catch (RuntimeException ex) {
            log.warn("Reserve for order {} failed: {}", orderId, ex.toString());
            return new ReserveOutcome.Unavailable();
        }
    }

    /** Turns the reservation into a sale. False if inventory did not confirm it (scenario M2). */
    public boolean commit(UUID orderId) {
        try {
            calls.retryable(ResilientCalls.INVENTORY, () -> {
                client.commit(orderId);
                return null;
            });
            return true;
        } catch (RuntimeException ex) {
            log.warn("Commit for order {} failed, its stock stays reserved: {}", orderId, ex.toString());
            return false;
        }
    }

    /** Returns the reserved stock. False if inventory did not confirm it (scenario M3). */
    public boolean release(UUID orderId) {
        try {
            calls.retryable(ResilientCalls.INVENTORY, () -> {
                client.release(orderId);
                return null;
            });
            return true;
        } catch (RuntimeException ex) {
            log.warn("Release for order {} failed, its stock stays reserved: {}", orderId, ex.toString());
            return false;
        }
    }
}
