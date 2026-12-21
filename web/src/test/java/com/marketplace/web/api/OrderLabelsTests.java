package com.marketplace.web.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OrderLabelsTests {

    private final OrderLabels labels = new OrderLabels();

    @Test
    void statusLabels() {
        assertThat(labels.status("PENDING")).isEqualTo("Đang giữ hàng");
        assertThat(labels.status("RESERVED")).isEqualTo("Chờ thanh toán");
        assertThat(labels.status("PAYING")).isEqualTo("Đang thanh toán");
        assertThat(labels.status("PAID")).isEqualTo("Đã thanh toán");
        assertThat(labels.status("SELLER_CONFIRMED")).isEqualTo("Đã chuẩn bị hàng");
        assertThat(labels.status("CANCELLED")).isEqualTo("Đã huỷ");
        assertThat(labels.status("SHIPPING")).isEqualTo("Đang giao");
        assertThat(labels.status("DELIVERED")).isEqualTo("Đã giao");
    }

    @Test
    void cancelReasonLabels() {
        assertThat(labels.cancelReason("OUT_OF_STOCK")).isEqualTo("Hết hàng");
        assertThat(labels.cancelReason("PAYMENT_EXPIRED")).isEqualTo("Quá hạn thanh toán");
        assertThat(labels.cancelReason("BUYER_CANCELLED")).isEqualTo("Bạn đã huỷ đơn");
        assertThat(labels.cancelReason(null)).isNull();
    }

    @Test
    void removedReasons_areShownAsTheyAre() {
        assertThat(labels.cancelReason("PAYMENT_DECLINED")).isEqualTo("PAYMENT_DECLINED");
        assertThat(labels.cancelReason("INVENTORY_UNAVAILABLE")).isEqualTo("INVENTORY_UNAVAILABLE");
    }

    @Test
    void paymentFailureLabel() {
        assertThat(labels.paymentFailure("INSUFFICIENT_FUNDS")).isEqualTo("ví không đủ tiền");
        assertThat(labels.paymentFailure("SOMETHING_NEW")).isEqualTo("SOMETHING_NEW");
        assertThat(labels.paymentFailure(null)).isNull();
    }

    @Test
    void inProgress_isTheStatusesThatStillMoveOnTheirOwn() {
        assertThat(labels.inProgress("PENDING")).isTrue();
        assertThat(labels.inProgress("RESERVED")).isTrue();
        assertThat(labels.inProgress("PAYING")).isTrue();
        assertThat(labels.inProgress("SELLER_CONFIRMED")).isTrue();
        assertThat(labels.inProgress("SHIPPING")).isTrue();
        assertThat(labels.inProgress("PAID")).isFalse();
        assertThat(labels.inProgress("DELIVERED")).isFalse();
        assertThat(labels.inProgress("CANCELLED")).isFalse();
    }

    @Test
    void unknownReason_isShownAsItIs() {
        assertThat(labels.cancelReason("SOMETHING_NEW")).isEqualTo("SOMETHING_NEW");
    }

    private static ApiDtos.TimelineEntry entry(String type, String status, String cancelReason, String failure,
            String tracking) {
        return new ApiDtos.TimelineEntry(type, status, cancelReason, failure, tracking,
                java.time.Instant.parse("2026-12-02T09:30:00Z"));
    }

    @Test
    void timelineLabels() {
        assertThat(labels.event(entry("OrderPlaced", "PENDING", null, null, null))).isEqualTo("Đã đặt hàng");
        assertThat(labels.event(entry("OrderReserved", "RESERVED", null, null, null))).isEqualTo("Đã giữ hàng");
        assertThat(labels.event(entry("OrderPaymentStarted", "PAYING", null, null, null))).isNull();
        assertThat(labels.event(entry("OrderPaymentFailed", "RESERVED", null, "INSUFFICIENT_FUNDS", null)))
                .isEqualTo("Thanh toán không thành công: ví không đủ tiền");
        assertThat(labels.event(entry("OrderPaymentFailed", "RESERVED", null, null, null)))
                .isEqualTo("Thanh toán không thành công");
        assertThat(labels.event(entry("OrderPaid", "PAID", null, null, null))).isEqualTo("Đã thanh toán");
        assertThat(labels.event(entry("OrderSellerConfirmed", "SELLER_CONFIRMED", null, null, null)))
                .isEqualTo("Người bán đã chuẩn bị hàng");
        assertThat(labels.event(entry("OrderShipped", "SHIPPING", null, null, "MP123")))
                .isEqualTo("Đang giao · Mã vận đơn: MP123");
        assertThat(labels.event(entry("OrderShipped", "SHIPPING", null, null, null))).isEqualTo("Đang giao");
        assertThat(labels.event(entry("OrderDelivered", "DELIVERED", null, null, null))).isEqualTo("Đã giao");
        assertThat(labels.event(entry("OrderCancelled", "CANCELLED", "OUT_OF_STOCK", null, null)))
                .isEqualTo("Đã huỷ · Hết hàng");
        assertThat(labels.event(entry("OrderCancelled", "CANCELLED", null, null, null))).isEqualTo("Đã huỷ");
        assertThat(labels.event(entry("OrderSomethingNew", "RETURNED", null, null, null))).isEqualTo("RETURNED");
    }
}
