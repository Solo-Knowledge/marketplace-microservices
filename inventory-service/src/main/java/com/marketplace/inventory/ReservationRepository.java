package com.marketplace.inventory;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ReservationRepository extends JpaRepository<Reservation, UUID> {

    boolean existsByOrderId(UUID orderId);

    List<Reservation> findByOrderIdAndStatus(UUID orderId, Reservation.Status status);
}
