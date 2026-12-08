package com.marketplace.order;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface OrderRepository extends JpaRepository<Order, UUID> {

    Page<Order> findByBuyerId(String buyerId, Pageable pageable);

    Page<Order> findByShopId(UUID shopId, Pageable pageable);

    Page<Order> findByShopIdAndStatus(UUID shopId, OrderStatus status, Pageable pageable);
}
