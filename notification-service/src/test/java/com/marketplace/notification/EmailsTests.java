package com.marketplace.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.marketplace.notification.Emails.Draft;
import com.marketplace.notification.Emails.Recipient;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EmailsTests {

    static final UUID ORDER = UUID.fromString("3f9a0c21-be00-4a3c-9d2e-0123456789ab");
    static final String SHORT = "3f9a0c21";
    static final String ORDER_LINE = "Mã đơn: " + ORDER;

    @Test
    void reserved_tellsTheBuyerToPay() {
        var drafts = Emails.forEvent("OrderReserved", event("RESERVED", null, null, null));

        assertThat(drafts).hasSize(1);
        Draft draft = drafts.get(0);
        assertThat(draft.who()).isEqualTo(Recipient.BUYER);
        assertThat(draft.subject()).isEqualTo("Đơn " + SHORT + " đang chờ thanh toán");
        assertThat(draft.body()).contains("Nhà Trà", "1,234.50", "Hạn thanh toán: 11/12/2026 15:15");
        assertThat(draft.body()).endsWith(ORDER_LINE);
    }

    @Test
    void paymentFailed_explainsAndAsksToRetryBeforeTheDeadline() {
        var drafts = Emails.forEvent("OrderPaymentFailed", event("RESERVED", null, "INSUFFICIENT_FUNDS", null));

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).who()).isEqualTo(Recipient.BUYER);
        assertThat(drafts.get(0).subject()).isEqualTo("Thanh toán đơn " + SHORT + " chưa thành công");
        assertThat(drafts.get(0).body()).contains("Lý do: ví không đủ tiền", "11/12/2026 15:15")
                .endsWith(ORDER_LINE);
    }

    @Test
    void paymentFailed_unknownCodeIsPrintedAsItIs() {
        var drafts = Emails.forEvent("OrderPaymentFailed", event("RESERVED", null, "SOMETHING_NEW", null));

        assertThat(drafts.get(0).body()).contains("Lý do: SOMETHING_NEW");
    }

    @Test
    void paid_emailsBuyerAndSeller() {
        var drafts = Emails.forEvent("OrderPaid", event("PAID", null, null, null));

        assertThat(drafts).hasSize(2);
        Draft buyer = drafts.get(0);
        assertThat(buyer.who()).isEqualTo(Recipient.BUYER);
        assertThat(buyer.subject()).isEqualTo("Đơn " + SHORT + " đã được thanh toán");
        assertThat(buyer.body()).contains("Nhà Trà", "1,234.50").endsWith(ORDER_LINE);
        Draft seller = drafts.get(1);
        assertThat(seller.who()).isEqualTo(Recipient.SELLER);
        assertThat(seller.subject()).isEqualTo("Shop Nhà Trà có đơn mới đã thanh toán");
        assertThat(seller.body()).contains("Trà sen × 2", "Mứt gừng × 1").endsWith(ORDER_LINE);
    }

    @Test
    void cancelled_usesTheLabelsOfTheWeb() {
        assertCancelled("OUT_OF_STOCK", "Lý do: Hết hàng");
        assertCancelled("PAYMENT_EXPIRED", "Lý do: Quá hạn thanh toán");
        assertCancelled("BUYER_CANCELLED", "Lý do: Bạn đã huỷ đơn");
        assertCancelled("NEW_REASON", "Lý do: NEW_REASON");
    }

    private void assertCancelled(String reason, String expected) {
        var drafts = Emails.forEvent("OrderCancelled", event("CANCELLED", reason, null, null));

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).who()).isEqualTo(Recipient.BUYER);
        assertThat(drafts.get(0).subject()).isEqualTo("Đơn " + SHORT + " đã bị huỷ");
        assertThat(drafts.get(0).body()).contains(expected).endsWith(ORDER_LINE);
    }

    @Test
    void shipped_carriesTheTrackingCode() {
        var drafts = Emails.forEvent("OrderShipped", event("SHIPPING", null, null, "MP3F9A0C21BE"));

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).who()).isEqualTo(Recipient.BUYER);
        assertThat(drafts.get(0).subject()).isEqualTo("Đơn " + SHORT + " đang được giao");
        assertThat(drafts.get(0).body()).contains("Mã vận đơn: MP3F9A0C21BE").endsWith(ORDER_LINE);
    }

    @Test
    void delivered_namesTheShop() {
        var drafts = Emails.forEvent("OrderDelivered", event("DELIVERED", null, null, "MP3F9A0C21BE"));

        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).who()).isEqualTo(Recipient.BUYER);
        assertThat(drafts.get(0).subject()).isEqualTo("Đơn " + SHORT + " đã giao thành công");
        assertThat(drafts.get(0).body()).contains("Nhà Trà").endsWith(ORDER_LINE);
    }

    @Test
    void otherTypes_sendNothing() {
        for (String type : List.of("OrderPlaced", "OrderPaymentStarted", "OrderSellerConfirmed")) {
            assertThat(Emails.forEvent(type, event("PENDING", null, null, null))).as(type).isEmpty();
        }
    }

    @Test
    void amountsAndTimesAreFormattedForVietnam() {
        var event = event("RESERVED", null, null, null);

        assertThat(Emails.forEvent("OrderReserved", event).get(0).body())
                .contains("1,234.50")
                .contains("11/12/2026 15:15");
    }

    private static OrderEvent event(String status, String cancelReason, String paymentFailure, String trackingCode) {
        return new OrderEvent(ORDER, "b1", "s1", "Nhà Trà", status, cancelReason, new BigDecimal("1234.5"),
                Instant.parse("2026-12-11T08:15:00Z"), paymentFailure, trackingCode,
                List.of(new OrderEvent.Line("Trà sen", 2), new OrderEvent.Line("Mứt gừng", 1)));
    }
}
