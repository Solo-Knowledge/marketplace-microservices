package com.marketplace.catalog;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface ShopRepository extends JpaRepository<Shop, UUID> {

    Page<Shop> findByOwnerId(String ownerId, Pageable pageable);
}
