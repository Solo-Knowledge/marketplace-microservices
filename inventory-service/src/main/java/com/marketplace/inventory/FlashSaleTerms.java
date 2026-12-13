package com.marketplace.inventory;

import com.marketplace.common.error.NotFoundException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * What a claim needs to know about a sale, kept in memory: a claim must not cost a database read. Price,
 * product and times never change once a sale is created, so nothing is ever evicted.
 */
@Component
class FlashSaleTerms {

    record Terms(UUID saleId, UUID productId, BigDecimal price, Instant startsAt, Instant endsAt) {

        boolean isOpenAt(Instant now) {
            return !now.isBefore(startsAt) && now.isBefore(endsAt);
        }
    }

    private final FlashSaleRepository sales;
    private final Map<UUID, Terms> cache = new ConcurrentHashMap<>();

    FlashSaleTerms(FlashSaleRepository sales) {
        this.sales = sales;
    }

    Terms of(UUID saleId) {
        Terms cached = cache.get(saleId);
        if (cached != null) {
            return cached;
        }
        // Loaded outside the map's lock; two threads loading the same sale get the same values.
        Terms loaded = sales.findById(saleId)
                .map(sale -> new Terms(sale.getId(), sale.getProductId(), sale.getPrice(), sale.getStartsAt(),
                        sale.getEndsAt()))
                .orElseThrow(() -> new NotFoundException("Flash sale", saleId));
        Terms raced = cache.putIfAbsent(saleId, loaded);
        return raced != null ? raced : loaded;
    }
}
