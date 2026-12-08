package com.marketplace.inventory;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface StockItemRepository extends JpaRepository<StockItem, UUID> {

    /** Reads the row and locks it until the transaction ends, so the write cannot lose a race. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from StockItem s where s.productId = :productId")
    Optional<StockItem> findForUpdate(UUID productId);
}
