package com.marketplace.payment;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface PaymentAttemptRepository extends JpaRepository<PaymentAttempt, UUID> {

    /**
     * Takes up to 20 due attempts: each is hidden for the lease and its try counted. Another runner skips
     * the rows this one holds, and a runner that dies leaves them to come due again.
     */
    @Query(value = """
            UPDATE payment_attempts SET next_try_at = now() + make_interval(secs => :leaseSeconds),
                                        tries = tries + 1
            WHERE id IN (SELECT id FROM payment_attempts
                         WHERE status = 'PENDING' AND next_try_at <= now()
                         ORDER BY next_try_at LIMIT 20 FOR UPDATE SKIP LOCKED)
            RETURNING *
            """, nativeQuery = true)
    List<PaymentAttempt> claimDue(@Param("leaseSeconds") double leaseSeconds);
}
