package com.marketplace.order;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Cancels reserved orders that were not paid in time, and gives their stock back. */
@Component
class PaymentDeadlineJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentDeadlineJob.class);

    private static final int BATCH_SIZE = 100;

    private final OrderRepository orders;
    private final OrderService orderService;

    PaymentDeadlineJob(OrderRepository orders, OrderService orderService) {
        this.orders = orders;
        this.orderService = orderService;
    }

    /** @return the number of orders cancelled */
    @Scheduled(fixedDelayString = "${marketplace.order.deadline-check-interval:5s}")
    int expireOverdue() {
        Instant now = Instant.now();
        int expired = 0;
        // One transaction per order, so one that was changed meanwhile (say, paid) does not hold up the others.
        for (var orderId : orders.findOverdueReservedIds(now, PageRequest.ofSize(BATCH_SIZE))) {
            try {
                if (orderService.expirePayment(orderId, now)) {
                    expired++;
                }
            } catch (OptimisticLockingFailureException ex) {
                log.debug("Order {} changed while expiring it, skipping", orderId);
            }
        }
        if (expired > 0) {
            log.info("Cancelled {} orders whose payment deadline passed", expired);
        }
        return expired;
    }
}
