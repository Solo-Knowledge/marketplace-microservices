package com.marketplace.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.marketplace.TestcontainersConfiguration;
import com.marketplace.payment.PaymentResult.Declined;
import com.marketplace.payment.PaymentResult.Succeeded;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentServiceTests {

    @Autowired
    PaymentApi payments;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TransactionTemplate transactions;

    final UUID orderId = UUID.randomUUID();

    @Test
    void charge_underLimit_succeedsAndRecordsPayment() {
        var result = charge("9999.99");

        assertThat(result).isInstanceOf(Succeeded.class);
        assertRecorded(((Succeeded) result).paymentId(), "SUCCEEDED", null);
    }

    @Test
    void charge_overLimit_isDeclinedAndRecorded() {
        var result = charge("10000.01");

        assertThat(result).isInstanceOfSatisfying(Declined.class, declined -> {
            assertThat(declined.reason()).isEqualTo("Amount exceeds fake card limit");
            assertRecorded(declined.paymentId(), "DECLINED", "Amount exceeds fake card limit");
        });
    }

    @Test
    void charge_atLimit_succeeds() {
        assertThat(charge("10000.00")).isInstanceOf(Succeeded.class);
    }

    // The largest cart line the catalog and cart allow: 999999999999.99 x 99.
    @Test
    void charge_hugeAmount_isDeclinedNotAnError() {
        assertThat(charge("98999999999999.01")).isInstanceOf(Declined.class);
    }

    @Test
    void charge_sameOrderTwice_violatesUniqueConstraint() {
        charge("10.00");

        assertThatThrownBy(() -> charge("10.00")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void charge_outsideTransaction_fails() {
        assertThatThrownBy(() -> payments.charge(orderId, "b1", BigDecimal.TEN))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private PaymentResult charge(String amount) {
        return transactions.execute(status -> payments.charge(orderId, "b1", new BigDecimal(amount)));
    }

    private void assertRecorded(UUID paymentId, String status, String reason) {
        var row = jdbcTemplate.queryForMap(
                "SELECT order_id, status, decline_reason FROM payments WHERE id = ?", paymentId);
        assertThat(row).containsEntry("order_id", orderId).containsEntry("status", status)
                .containsEntry("decline_reason", reason);
    }
}
