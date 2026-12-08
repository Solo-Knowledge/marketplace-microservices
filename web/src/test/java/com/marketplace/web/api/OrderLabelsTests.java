package com.marketplace.web.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OrderLabelsTests {

    private final OrderLabels labels = new OrderLabels();

    @Test
    void labelsForUnavailableReasons() {
        assertThat(labels.cancelReason("INVENTORY_UNAVAILABLE"))
                .isEqualTo("Kho hàng tạm thời không phản hồi, vui lòng thử lại");
        assertThat(labels.cancelReason("PAYMENT_UNAVAILABLE")).isEqualTo("Thanh toán tạm thời không phản hồi");
    }

    @Test
    void unknownReason_isShownAsItIs() {
        assertThat(labels.cancelReason("SOMETHING_NEW")).isEqualTo("SOMETHING_NEW");
    }
}
