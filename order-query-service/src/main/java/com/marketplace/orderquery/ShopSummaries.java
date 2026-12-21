package com.marketplace.orderquery;

import com.marketplace.orderquery.SummaryDtos.Day;
import com.marketplace.orderquery.SummaryDtos.Revenue;
import com.marketplace.orderquery.SummaryDtos.ShopSummary;
import com.marketplace.orderquery.SummaryDtos.TopProduct;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** The seller's shop overview, computed from the read model. */
@Component
class ShopSummaries {

    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final int TOP = 5;

    private final JdbcClient jdbc;

    ShopSummaries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One snapshot for the three queries, so the numbers agree while events keep arriving. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    ShopSummary of(UUID shopId, String sellerId, DayRange range) {
        Map<String, Long> counts = new HashMap<>();
        jdbc.sql("SELECT status, count(*) AS n FROM orders WHERE shop_id = :shopId AND seller_id = :sellerId GROUP BY status")
                .param("shopId", shopId).param("sellerId", sellerId)
                .query(rs -> {
                    counts.put(rs.getString("status"), rs.getLong("n"));
                });
        // known statuses first, in their order; one this service does not know goes last
        Map<String, Long> statusCounts = new LinkedHashMap<>();
        for (OrderStatus status : OrderStatus.values()) {
            statusCounts.put(status.name(), counts.remove(status.name()) instanceof Long n ? n : 0L);
        }
        counts.keySet().stream().sorted().forEach(status -> statusCounts.put(status, counts.get(status)));

        Map<LocalDate, Day> paidByDay = new HashMap<>();
        jdbc.sql("""
                        SELECT (paid_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date AS day, sum(total) AS total,
                               count(*) AS paid_orders
                        FROM orders
                        WHERE shop_id = :shopId AND seller_id = :sellerId AND paid_at >= :start AND paid_at < :end
                        GROUP BY 1""")
                .param("shopId", shopId).param("sellerId", sellerId)
                .param("start", range.start()).param("end", range.end())
                .query(rs -> {
                    LocalDate day = rs.getObject("day", LocalDate.class);
                    paidByDay.put(day, new Day(day, rs.getBigDecimal("total"), rs.getLong("paid_orders")));
                });
        List<Day> byDay = new ArrayList<>();
        BigDecimal total = ZERO;
        long paidOrders = 0;
        for (LocalDate day = range.from(); !day.isAfter(range.to()); day = day.plusDays(1)) {
            Day paid = paidByDay.getOrDefault(day, new Day(day, ZERO, 0));
            byDay.add(paid);
            total = total.add(paid.total());
            paidOrders += paid.paidOrders();
        }

        // the name comes from the newest order, so a renamed product shows its current name
        List<TopProduct> top = jdbc.sql("""
                        SELECT l.product_id,
                               (array_agg(l.product_name ORDER BY o.created_at DESC, o.order_id DESC))[1] AS product_name,
                               sum(l.quantity) AS quantity, sum(l.unit_price * l.quantity) AS revenue
                        FROM orders o JOIN order_lines l ON l.order_id = o.order_id
                        WHERE o.shop_id = :shopId AND o.seller_id = :sellerId
                          AND o.paid_at >= :start AND o.paid_at < :end
                        GROUP BY l.product_id
                        ORDER BY quantity DESC, revenue DESC, product_name, l.product_id
                        LIMIT :top""")
                .param("shopId", shopId).param("sellerId", sellerId)
                .param("start", range.start()).param("end", range.end()).param("top", TOP)
                .query((rs, row) -> new TopProduct(rs.getObject("product_id", UUID.class),
                        rs.getString("product_name"), rs.getLong("quantity"), rs.getBigDecimal("revenue")))
                .list();
        return new ShopSummary(range.from(), range.to(), statusCounts, new Revenue(total, paidOrders, byDay), top);
    }
}
