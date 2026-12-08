package com.marketplace.inventory;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface StockItemRepository extends JpaRepository<StockItem, UUID> {
}
