package com.marketplace.cart;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface CartItemRepository extends JpaRepository<CartItem, CartItem.Key> {

    @Query("select i from CartItem i where i.id.buyerId = :buyerId order by i.addedAt, i.id.productId")
    List<CartItem> findByBuyer(@Param("buyerId") String buyerId);

    // One statement, so two requests adding the same new product cannot collide on the primary key.
    @Modifying
    @Query(value = """
            INSERT INTO cart_items (buyer_id, product_id, quantity, added_at)
            VALUES (:buyerId, :productId, :quantity, now())
            ON CONFLICT (buyer_id, product_id) DO UPDATE SET quantity = EXCLUDED.quantity
            """, nativeQuery = true)
    void upsert(@Param("buyerId") String buyerId, @Param("productId") UUID productId,
            @Param("quantity") int quantity);

    @Modifying
    @Query("delete from CartItem i where i.id.buyerId = :buyerId and i.id.productId in :productIds")
    void delete(@Param("buyerId") String buyerId, @Param("productIds") Collection<UUID> productIds);
}
