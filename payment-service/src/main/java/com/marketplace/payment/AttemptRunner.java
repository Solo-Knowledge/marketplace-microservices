package com.marketplace.payment;

import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Charges the pending attempts. An attempt is claimed for a lease, the wallet is asked outside any
 * transaction, and the answer is recorded with its outbox message in one transaction. A runner that dies
 * in between leaves the attempt to come due again, and the wallet is asked again with the same attempt id.
 */
@Component
class AttemptRunner {

    private static final Logger log = LoggerFactory.getLogger(AttemptRunner.class);

    record PaymentSucceeded(UUID attemptId, UUID orderId) {
    }

    record PaymentFailed(UUID attemptId, UUID orderId, String reason) {
    }

    private final PaymentAttemptRepository attempts;
    private final Wallet wallet;
    private final Outbox outbox;
    private final TransactionTemplate tx;
    private final double leaseSeconds;

    AttemptRunner(PaymentAttemptRepository attempts, Wallet wallet, Outbox outbox,
                  PlatformTransactionManager txManager,
                  @Value("${marketplace.payment.claim-lease:60s}") Duration claimLease) {
        this.attempts = attempts;
        this.wallet = wallet;
        this.outbox = outbox;
        this.tx = new TransactionTemplate(txManager);
        this.leaseSeconds = claimLease.toMillis() / 1000.0;
    }

    /** @return how many attempts were charged */
    @Scheduled(fixedDelayString = "${marketplace.payment.poll-interval:500ms}")
    int runDue() {
        List<PaymentAttempt> claimed = tx.execute(status -> attempts.claimDue(leaseSeconds));
        if (claimed == null) {
            return 0;
        }
        for (PaymentAttempt attempt : claimed) {
            try {
                WalletAnswer answer = wallet.debit(attempt.getBuyerId(), attempt.getId(), attempt.getAmount());
                tx.executeWithoutResult(status -> record(attempt.getId(), answer));
            } catch (RuntimeException e) {
                // Left claimed: it comes due again when the lease ends.
                log.warn("Charging attempt {} failed, it will be tried again", attempt.getId(), e);
            }
        }
        return claimed.size();
    }

    private void record(UUID attemptId, WalletAnswer answer) {
        PaymentAttempt attempt = attempts.findById(attemptId).orElseThrow();
        if (!attempt.isPending()) {
            return;
        }
        String key = attempt.getOrderId().toString();
        switch (answer) {
            case WalletAnswer.Succeeded succeeded -> {
                attempt.succeed(Instant.now());
                outbox.append(Topics.PAYMENT_EVENTS, key, "PaymentSucceeded",
                        new PaymentSucceeded(attempt.getId(), attempt.getOrderId()));
            }
            case WalletAnswer.InsufficientFunds insufficient -> {
                attempt.fail("INSUFFICIENT_FUNDS", Instant.now());
                outbox.append(Topics.PAYMENT_EVENTS, key, "PaymentFailed",
                        new PaymentFailed(attempt.getId(), attempt.getOrderId(), "INSUFFICIENT_FUNDS"));
            }
        }
    }
}
