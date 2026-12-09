package com.marketplace.inventory;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ReservationRepository extends JpaRepository<Reservation, UUID> {

    boolean existsByOrderId(UUID orderId);

    boolean existsByOrderIdAndStatus(UUID orderId, Reservation.Status status);

    List<Reservation> findByStatusAndCreatedAtBefore(Reservation.Status status, Instant cutoff);

    List<Reservation> findByOrderIdAndStatus(UUID orderId, Reservation.Status status);
}
