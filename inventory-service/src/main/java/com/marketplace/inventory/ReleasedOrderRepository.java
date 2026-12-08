package com.marketplace.inventory;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ReleasedOrderRepository extends JpaRepository<ReleasedOrder, UUID> {
}
