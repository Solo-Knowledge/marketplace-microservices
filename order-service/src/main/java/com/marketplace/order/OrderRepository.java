package com.marketplace.order;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface OrderRepository extends JpaRepository<Order, UUID> {

    Page<Order> findByBuyerId(String buyerId, Pageable pageable);

    Page<Order> findByShopIdAndSellerId(UUID shopId, String sellerId, Pageable pageable);

    Page<Order> findByShopIdAndSellerIdAndStatus(UUID shopId, String sellerId, OrderStatus status,
            Pageable pageable);
}
