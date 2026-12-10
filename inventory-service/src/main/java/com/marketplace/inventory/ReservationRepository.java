package com.marketplace.inventory;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

interface ReservationRepository extends JpaRepository<Reservation, UUID> {

    boolean existsByOrderId(UUID orderId);

    boolean existsByOrderIdAndStatus(UUID orderId, Reservation.Status status);

    List<Reservation> findByStatusAndCreatedAtBefore(Reservation.Status status, Instant cutoff);

    /**
     * Reads the order's reservations in that status and locks them until the transaction ends. A caller that
     * had to wait gets the rows as the other transaction left them: under READ COMMITTED PostgreSQL checks the
     * status again, so a reservation released or committed meanwhile is no longer returned. Ordered by id so
     * two transactions lock one order's rows in the same order.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<Reservation> findByOrderIdAndStatusOrderByIdAsc(UUID orderId, Reservation.Status status);
}
