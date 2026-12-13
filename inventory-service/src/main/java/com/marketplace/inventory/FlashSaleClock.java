package com.marketplace.inventory;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves sales along: opens each at its start and ends it at its end, giving what is left back to available stock.
 * Readers do not wait for this; they decide the status from the clock.
 */
@Component
class FlashSaleClock {

    private static final Logger log = LoggerFactory.getLogger(FlashSaleClock.class);

    private final FlashSaleRepository sales;
    private final StockItemRepository stockItems;
    private final ClaimStrategy claims;
    private final TransactionTemplate transactions;

    FlashSaleClock(FlashSaleRepository sales, StockItemRepository stockItems, ClaimStrategy claims,
            TransactionTemplate transactions) {
        this.sales = sales;
        this.stockItems = stockItems;
        this.claims = claims;
        this.transactions = transactions;
    }

    @Scheduled(fixedDelayString = "${marketplace.inventory.flash-sale.clock-interval:1s}")
    void tick() {
        Instant now = Instant.now();
        // Ends first, so a sale that is already over is never opened.
        for (FlashSale due : sales.findByStatusInAndEndsAtLessThanEqual(
                Set.of(FlashSale.Status.SCHEDULED, FlashSale.Status.OPEN), now)) {
            // One transaction per sale, so one failure does not hold back the rest.
            run("end", due.getId(), () -> end(due.getId(), now));
        }
        for (FlashSale due : sales.findByStatusAndStartsAtLessThanEqual(FlashSale.Status.SCHEDULED, now)) {
            run("open", due.getId(), () -> open(due.getId(), now));
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void rebuildOpenSales() {
        for (FlashSale sale : sales.findByStatus(FlashSale.Status.OPEN)) {
            try {
                claims.open(sale);
            } catch (RuntimeException ex) {
                log.error("Could not rebuild the counter of flash sale {}", sale.getId(), ex);
            }
        }
    }

    private void run(String what, UUID id, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            log.error("Could not {} flash sale {}; will retry next run", what, id, ex);
        }
    }

    private void open(UUID id, Instant now) {
        FlashSale opened = transactions.execute(status -> {
            FlashSale sale = sales.findForUpdate(id).orElse(null);
            if (sale == null || sale.getStatus() != FlashSale.Status.SCHEDULED || !sale.getEndsAt().isAfter(now)) {
                return null;
            }
            sale.open();
            return sales.saveAndFlush(sale);
        });
        if (opened != null) {
            claims.open(opened);
            log.info("Flash sale {} is open", id);
        }
    }

    private void end(UUID id, Instant now) {
        Boolean ended = transactions.execute(status -> {
            FlashSale sale = sales.findForUpdate(id).orElse(null);
            if (sale == null || sale.getStatus() == FlashSale.Status.ENDED) {
                return false;
            }
            // Lock order: flash_sales, then stock_items.
            StockItem stock = stockItems.findForUpdate(sale.getProductId()).orElseThrow();
            stock.returnFromSale(sale.end());
            sales.saveAndFlush(sale);
            return true;
        });
        if (Boolean.TRUE.equals(ended)) {
            claims.close(id);
            log.info("Flash sale {} has ended", id);
        }
    }
}
