package com.marketplace.inventory;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface FlashSaleRepository extends JpaRepository<FlashSale, UUID> {

    /** Lock order is reservations, then flash_sales, then stock_items. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from FlashSale f where f.id = :id")
    Optional<FlashSale> findForUpdate(UUID id);

    List<FlashSale> findByStatusAndStartsAtLessThanEqual(FlashSale.Status status, Instant startsAt);

    List<FlashSale> findByStatusInAndEndsAtLessThanEqual(Collection<FlashSale.Status> statuses, Instant endsAt);

    List<FlashSale> findByProductIdAndStatusInOrderByStartsAtAsc(UUID productId,
            Collection<FlashSale.Status> statuses);

    List<FlashSale> findByStatus(FlashSale.Status status);
}
