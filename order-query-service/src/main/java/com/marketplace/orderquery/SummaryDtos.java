package com.marketplace.orderquery;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SummaryDtos {

    private SummaryDtos() {
    }

    /** {@code statusCounts} covers every order of the shop; revenue and topProducts only the range. */
    record ShopSummary(LocalDate from, LocalDate to, Map<String, Long> statusCounts, Revenue revenue,
            List<TopProduct> topProducts) {
    }

    record Revenue(BigDecimal total, long paidOrders, List<Day> byDay) {
    }

    record Day(LocalDate date, BigDecimal total, long paidOrders) {
    }

    record TopProduct(UUID productId, String productName, long quantity, BigDecimal revenue) {
    }
}
