package com.marketplace.inventory;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Safety net: gives back stock that an order reserved and then never committed or released. */
@Component
class ReservationExpiry {

    private static final Logger log = LoggerFactory.getLogger(ReservationExpiry.class);

    private final ReservationRepository reservations;
    private final ReservationService reservationService;
    private final TransactionTemplate transactions;
    private final Duration ttl;

    ReservationExpiry(ReservationRepository reservations, ReservationService reservationService,
            TransactionTemplate transactions,
            @Value("${marketplace.inventory.reservation-ttl:24h}") Duration ttl) {
        this.reservations = reservations;
        this.reservationService = reservationService;
        this.transactions = transactions;
        this.ttl = ttl;
    }

    /** @return the number of orders whose reservations were released */
    @Scheduled(fixedDelayString = "${marketplace.inventory.expiry-check-interval:1h}")
    int releaseExpired() {
        Instant cutoff = Instant.now().minus(ttl);
        List<UUID> expired = reservations.findByStatusAndCreatedAtBefore(Reservation.Status.RESERVED, cutoff)
                .stream().map(Reservation::getOrderId).distinct().toList();
        int released = 0;
        for (UUID orderId : expired) {
            // One transaction per order, so one failure does not hold back the rest.
            try {
                transactions.executeWithoutResult(status -> reservationService.release(orderId));
                log.warn("Released the reservation of order {} after {}", orderId, ttl);
                released++;
            } catch (RuntimeException ex) {
                log.error("Could not release the expired reservation of order {}; will retry next run", orderId, ex);
            }
        }
        return released;
    }
}
