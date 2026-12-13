package com.marketplace.inventory;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Gives back the slots of buyers who claimed but did not order within the lease. */
@Component
class ClaimLeaseJob {

    private static final Logger log = LoggerFactory.getLogger(ClaimLeaseJob.class);

    private final FlashSaleRepository sales;
    private final ClaimStrategy claims;
    private final Duration claimLease;

    ClaimLeaseJob(FlashSaleRepository sales, ClaimStrategy claims,
            @Value("${marketplace.inventory.flash-sale.claim-lease:30s}") Duration claimLease) {
        this.sales = sales;
        this.claims = claims;
        this.claimLease = claimLease;
    }

    @Scheduled(fixedDelayString = "${marketplace.inventory.flash-sale.lease-check-interval:5s}")
    void returnExpiredClaims() {
        Instant claimedBefore = Instant.now().minus(claimLease);
        for (FlashSale sale : sales.findByStatus(FlashSale.Status.OPEN)) {
            try {
                int returned = claims.returnExpired(sale.getId(), claimedBefore);
                if (returned > 0) {
                    log.info("Returned {} expired claims of flash sale {}", returned, sale.getId());
                }
            } catch (RuntimeException ex) {
                log.error("Could not return the expired claims of flash sale {}; will retry next run",
                        sale.getId(), ex);
            }
        }
    }
}
