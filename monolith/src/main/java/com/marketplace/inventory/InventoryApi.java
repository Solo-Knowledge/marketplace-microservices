package com.marketplace.inventory;

import java.util.List;
import java.util.UUID;

/**
 * Stock reservations. Every method joins the caller's transaction and fails without one.
 * A concurrent write to the same stock surfaces as
 * {@link org.springframework.dao.OptimisticLockingFailureException}; retry the whole transaction.
 */
public interface InventoryApi {

    /** Reserves every line or, if any is short, nothing at all. */
    ReservationResult reserve(UUID orderId, List<ReservationLine> lines);

    /** Turns the order's reservations into a sale. Does nothing if there are none left. */
    void commit(UUID orderId);

    /** Returns the order's reserved stock. Does nothing if there is none left. */
    void release(UUID orderId);
}
