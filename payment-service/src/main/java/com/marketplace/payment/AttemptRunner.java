package com.marketplace.payment;

import com.marketplace.common.messaging.Outbox;
import com.marketplace.common.messaging.Topics;
import com.marketplace.common.tracing.TraceContexts;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;

/**
 * Charges the pending attempts. An attempt is claimed for a lease, the wallet is asked outside any
 * transaction, and the answer is recorded with its outbox message in one transaction. When the wallet gives
 * no answer, the attempt comes due again after a growing backoff and the wallet is asked again with the same
 * attempt id; a runner that dies in between leaves it to come due when the lease ends.
 */
@Component
class AttemptRunner {

    private static final Logger log = LoggerFactory.getLogger(AttemptRunner.class);

    /** {@code 2^30} seconds is far above any sensible cap, and still fits a long. */
    private static final int MAX_EXPONENT = 30;

    private static final int FAILURE_REASON_LENGTH = 64;

    record PaymentSucceeded(UUID attemptId, UUID orderId) {
    }

    record PaymentFailed(UUID attemptId, UUID orderId, String reason) {
    }

    private final PaymentAttemptRepository attempts;
    private final Wallet wallet;
    private final Outbox outbox;
    private final TraceContexts traces;
    private final TransactionTemplate tx;
    private final double leaseSeconds;
    private final Duration maxBackoff;

    AttemptRunner(PaymentAttemptRepository attempts, Wallet wallet, Outbox outbox, TraceContexts traces,
                  PlatformTransactionManager txManager,
                  @Value("${marketplace.payment.claim-lease:60s}") Duration claimLease,
                  @Value("${marketplace.payment.max-backoff:30s}") Duration maxBackoff) {
        this.attempts = attempts;
        this.wallet = wallet;
        this.outbox = outbox;
        this.traces = traces;
        this.tx = new TransactionTemplate(txManager);
        this.leaseSeconds = claimLease.toMillis() / 1000.0;
        this.maxBackoff = maxBackoff;
    }

    /**
     * How long to wait after the {@code tries}-th call got no answer: 1 s, 2 s, 4 s ... up to {@code max}.
     * The exponent is capped before the power is taken, so any number of tries is safe.
     */
    static Duration backoff(int tries, Duration max) {
        int exponent = Math.clamp(tries - 1L, 0, MAX_EXPONENT);
        Duration wait = Duration.ofSeconds(1L << exponent);
        return wait.compareTo(max) > 0 ? max : wait;
    }

    /** @return how many attempts were claimed */
    @Scheduled(fixedDelayString = "${marketplace.payment.poll-interval:500ms}")
    int runDue() {
        List<PaymentAttempt> claimed = tx.execute(status -> attempts.claimDue(leaseSeconds));
        if (claimed == null) {
            return 0;
        }
        for (PaymentAttempt attempt : claimed) {
            // Every try joins the trace of the command, however long after it the wallet is called.
            traces.continueIn(attempt.getTraceContext(), "charge wallet", () -> charge(attempt));
        }
        return claimed.size();
    }

    private void charge(PaymentAttempt attempt) {
        WalletAnswer answer;
        try {
            answer = wallet.debit(attempt.getBuyerId(), attempt.getId(), attempt.getAmount());
        } catch (RuntimeException e) {
            retryLater(attempt, e);
            return;
        }
        settle(attempt.getId(), answer);
    }

    private void retryLater(PaymentAttempt attempt, RuntimeException e) {
        Duration wait = backoff(attempt.getTries(), maxBackoff);
        tx.executeWithoutResult(status -> attempts.retryAfter(attempt.getId(), wait.toMillis() / 1000.0));
        if (e instanceof HttpClientErrorException.Unauthorized) {
            log.error("The wallet refused attempt {}: wrong wallet API key; trying again in {}",
                    attempt.getId(), wait, e);
        } else {
            log.warn("The wallet gave no answer for attempt {} (try {}); trying again in {}",
                    attempt.getId(), attempt.getTries(), wait, e);
        }
    }

    /**
     * Records the wallet's answer and its message in one transaction.
     *
     * @return {@code true} when this call recorded it; {@code false} when the attempt was settled already,
     *         and then nothing is published
     */
    boolean settle(UUID attemptId, WalletAnswer answer) {
        Boolean settled = tx.execute(status -> switch (answer) {
            case WalletAnswer.Succeeded succeeded -> {
                if (attempts.settle(attemptId, PaymentAttempt.SUCCEEDED, null) == 0) {
                    yield false;
                }
                UUID orderId = orderOf(attemptId);
                outbox.append(Topics.PAYMENT_EVENTS, orderId.toString(), "PaymentSucceeded",
                        new PaymentSucceeded(attemptId, orderId));
                yield true;
            }
            case WalletAnswer.InsufficientFunds insufficient -> {
                if (attempts.settle(attemptId, PaymentAttempt.FAILED, "INSUFFICIENT_FUNDS") == 0) {
                    yield false;
                }
                UUID orderId = orderOf(attemptId);
                outbox.append(Topics.PAYMENT_EVENTS, orderId.toString(), "PaymentFailed",
                        new PaymentFailed(attemptId, orderId, "INSUFFICIENT_FUNDS"));
                yield true;
            }
            case WalletAnswer.Rejected rejected -> {
                String detail = rejected.detail() == null ? null
                        : rejected.detail().substring(0, Math.min(rejected.detail().length(), FAILURE_REASON_LENGTH));
                if (attempts.settle(attemptId, PaymentAttempt.NEEDS_REVIEW, detail) == 0) {
                    yield false;
                }
                // Whether the buyer was debited is unknown: no message, the order waits for a person.
                log.error("The wallet rejected attempt {} of order {} ({}); it needs review",
                        attemptId, orderOf(attemptId), detail);
                yield true;
            }
        });
        return Boolean.TRUE.equals(settled);
    }

    private UUID orderOf(UUID attemptId) {
        return attempts.findById(attemptId).orElseThrow().getOrderId();
    }
}
