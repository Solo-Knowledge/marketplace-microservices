package com.marketplace.inventory;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Test helper: puts stock and running flash sales straight into the database. */
final class FlashSales {

    private final JdbcTemplate jdbc;
    private final FlashSaleRepository sales;

    FlashSales(JdbcTemplate jdbc, FlashSaleRepository sales) {
        this.jdbc = jdbc;
        this.sales = sales;
    }

    UUID stockedProduct(int available) {
        UUID productId = UUID.randomUUID();
        jdbc.update("INSERT INTO stock_items (product_id, shop_id, available, reserved, version, updated_at) "
                + "VALUES (?, ?, ?, 0, 0, now())", productId, UUID.randomUUID(), available);
        return productId;
    }

    /** An OPEN sale (started a minute ago, ends in ten) whose quota has been taken out of available. */
    FlashSale openSale(UUID productId, int quota) {
        Instant now = Instant.now();
        return sale(productId, quota, now.minus(1, ChronoUnit.MINUTES), now.plus(10, ChronoUnit.MINUTES));
    }

    /** A sale with the given times, its column OPEN, whose quota has been taken out of available. */
    FlashSale sale(UUID productId, int quota, Instant startsAt, Instant endsAt) {
        UUID shopId = jdbc.queryForObject("SELECT shop_id FROM stock_items WHERE product_id = ?", UUID.class, productId);
        FlashSale sale = new FlashSale(productId, shopId, new BigDecimal("29.00"), quota, startsAt, endsAt);
        sale.open();
        jdbc.update("UPDATE stock_items SET available = available - ? WHERE product_id = ?", quota, productId);
        return sales.save(sale);
    }
}
