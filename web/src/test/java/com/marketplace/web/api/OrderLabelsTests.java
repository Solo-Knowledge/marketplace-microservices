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
}
