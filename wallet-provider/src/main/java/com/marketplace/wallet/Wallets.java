package com.marketplace.wallet;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Wallets {

    public record DebitResult(String merchantTxnId, String status) {
    }

    private record StoredDebit(String buyerId, BigDecimal amount, String status) {
    }

    private final JdbcClient jdbc;

    public Wallets(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The order of the steps keeps a debit applied once: the insert of the debits row is the lock. A racing call
     * with the same id waits on it until the first one commits, then reads the first answer.
     */
    @Transactional
    public DebitResult debit(String buyerId, String merchantTxnId, BigDecimal amount) {
        int inserted = jdbc.sql("""
                INSERT INTO debits (merchant_txn_id, buyer_id, amount, status)
                VALUES (?, ?, ?, 'PROCESSING') ON CONFLICT (merchant_txn_id) DO NOTHING
                """).params(merchantTxnId, buyerId, amount).update();
        if (inserted == 0) {
            StoredDebit stored = jdbc.sql("SELECT buyer_id, amount, status FROM debits WHERE merchant_txn_id = ?")
                    .param(merchantTxnId)
                    .query((rs, n) -> new StoredDebit(rs.getString("buyer_id"), rs.getBigDecimal("amount"),
                            rs.getString("status")))
                    .single();
            if (!stored.buyerId().equals(buyerId) || stored.amount().compareTo(amount) != 0) {
                throw new DebitConflictException(merchantTxnId);
            }
            return new DebitResult(merchantTxnId, stored.status());
        }
        int updated = jdbc.sql("UPDATE wallets SET balance = balance - ? WHERE buyer_id = ? AND balance >= ?")
                .params(amount, buyerId, amount).update();
        String status = updated == 1 ? "SUCCEEDED" : "INSUFFICIENT_FUNDS";
        jdbc.sql("UPDATE debits SET status = ? WHERE merchant_txn_id = ?").params(status, merchantTxnId).update();
        return new DebitResult(merchantTxnId, status);
    }

    @Transactional
    public BigDecimal topUp(String buyerId, BigDecimal amount) {
        return jdbc.sql("""
                INSERT INTO wallets (buyer_id, balance) VALUES (?, ?)
                ON CONFLICT (buyer_id) DO UPDATE SET balance = wallets.balance + EXCLUDED.balance
                RETURNING balance
                """).params(buyerId, amount).query(BigDecimal.class).single();
    }

    @Transactional(readOnly = true)
    public BigDecimal balance(String buyerId) {
        List<BigDecimal> rows = jdbc.sql("SELECT balance FROM wallets WHERE buyer_id = ?").param(buyerId)
                .query(BigDecimal.class).list();
        return rows.isEmpty() ? new BigDecimal("0.00") : rows.get(0);
    }
}
