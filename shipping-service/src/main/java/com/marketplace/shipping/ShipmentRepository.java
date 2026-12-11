package com.marketplace.shipping;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface ShipmentRepository extends JpaRepository<Shipment, UUID> {

    /** One shipment per order: a second insert for the same order does nothing. */
    @Modifying
    @Query(value = """
            INSERT INTO shipments (order_id, status, dispatch_at)
            VALUES (:orderId, 'SCHEDULED', now() + make_interval(secs => :delaySeconds))
            ON CONFLICT (order_id) DO NOTHING
            """, nativeQuery = true)
    int createIfAbsent(@Param("orderId") UUID orderId, @Param("delaySeconds") double delaySeconds);

    /** Locks one due shipment; another runner skips the rows this one holds. */
    @Query(value = """
            SELECT * FROM shipments
            WHERE (status = 'SCHEDULED' AND dispatch_at <= now())
               OR (status = 'IN_TRANSIT' AND deliver_at <= now())
            ORDER BY order_id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<Shipment> lockNextDue();

    @Modifying
    @Query(value = """
            UPDATE shipments SET status = 'IN_TRANSIT', tracking_code = :trackingCode,
                                 deliver_at = now() + make_interval(secs => :delaySeconds), updated_at = now()
            WHERE order_id = :orderId AND status = 'SCHEDULED'
            """, nativeQuery = true)
    int markDispatched(@Param("orderId") UUID orderId, @Param("trackingCode") String trackingCode,
                       @Param("delaySeconds") double delaySeconds);

    @Modifying
    @Query(value = """
            UPDATE shipments SET status = 'DELIVERED', updated_at = now()
            WHERE order_id = :orderId AND status = 'IN_TRANSIT'
            """, nativeQuery = true)
    int markDelivered(@Param("orderId") UUID orderId);
}
