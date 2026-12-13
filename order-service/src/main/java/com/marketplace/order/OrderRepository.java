package com.marketplace.order;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface OrderRepository extends JpaRepository<Order, UUID> {

    List<Order> findByCheckoutIdOrderByCreatedAtAscIdAsc(UUID checkoutId);

    Optional<Order> findByFlashSaleIdAndBuyerId(UUID flashSaleId, String buyerId);

    Page<Order> findByBuyerId(String buyerId, Pageable pageable);

    Page<Order> findByShopIdAndSellerId(UUID shopId, String sellerId, Pageable pageable);

    Page<Order> findByShopIdAndSellerIdAndStatus(UUID shopId, String sellerId, OrderStatus status,
            Pageable pageable);

    /** Only {@code RESERVED}: an order being paid is never expired. */
    @Query("select o.id from Order o where o.status = com.marketplace.order.OrderStatus.RESERVED "
            + "and o.paymentDeadline <= :now order by o.paymentDeadline")
    List<UUID> findOverdueReservedIds(Instant now, Pageable limit);
}
