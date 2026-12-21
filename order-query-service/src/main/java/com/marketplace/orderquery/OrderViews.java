package com.marketplace.orderquery;

import com.marketplace.common.web.PageResponse;
import com.marketplace.orderquery.OrderDtos.BuyerOrderResponse;
import com.marketplace.orderquery.OrderDtos.LineResponse;
import com.marketplace.orderquery.OrderDtos.OrderResponse;
import com.marketplace.orderquery.OrderDtos.OrderSummary;
import com.marketplace.orderquery.OrderDtos.TimelineEntry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reads of the order read model. Always newest first; the caller's sort is ignored, as in order-service. */
@Component
class OrderViews {

    // order_id breaks ties, so pages of orders created in the same instant never overlap.
    private static final String NEWEST_FIRST = " ORDER BY created_at DESC, order_id";

    private static final String COLUMNS = """
            order_id, checkout_id, flash_sale_id, shop_id, shop_name, status, cancel_reason, total,
            payment_deadline, payment_failure, tracking_code, created_at, updated_at""";

    private final JdbcClient jdbc;

    OrderViews(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    PageResponse<OrderSummary> forBuyer(String buyerId, Pageable page) {
        List<OrderSummary> content = jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE buyer_id = :buyerId"
                        + NEWEST_FIRST + " LIMIT :limit OFFSET :offset")
                .param("buyerId", buyerId)
                .param("limit", page.getPageSize())
                .param("offset", page.getOffset())
                .query((rs, row) -> summary(rs))
                .list();
        long total = jdbc.sql("SELECT count(*) FROM orders WHERE buyer_id = :buyerId")
                .param("buyerId", buyerId).query(Long.class).single();
        return PageResponse.from(new PageImpl<>(content, page, total));
    }

    Optional<BuyerOrderResponse> oneForBuyer(UUID orderId, String buyerId) {
        List<OrderResponse> found = jdbc.sql("SELECT " + COLUMNS + " FROM orders WHERE order_id = :id AND buyer_id = :buyerId")
                .param("id", orderId)
                .param("buyerId", buyerId)
                .query((rs, row) -> detail(rs, List.of()))
                .list();
        if (found.isEmpty()) {
            return Optional.empty();
        }
        List<TimelineEntry> timeline = jdbc.sql("""
                        SELECT event_type, status, cancel_reason, payment_failure, tracking_code, occurred_at
                        FROM order_timeline WHERE order_id = :id ORDER BY version""")
                .param("id", orderId)
                .query((rs, row) -> new TimelineEntry(rs.getString("event_type"), rs.getString("status"),
                        rs.getString("cancel_reason"), rs.getString("payment_failure"),
                        rs.getString("tracking_code"), instant(rs, "occurred_at")))
                .list();
        return Optional.of(new BuyerOrderResponse(withLines(found).getFirst(), timeline));
    }

    PageResponse<OrderResponse> forSeller(UUID shopId, String sellerId, OrderFilter filter, Pageable page) {
        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE shop_id = :shopId AND seller_id = :sellerId");
        params.put("shopId", shopId);
        params.put("sellerId", sellerId);
        if (filter.status() != null) {
            where.append(" AND status = :status");
            params.put("status", filter.status().name());
        }
        DayRange days = new DayRange(filter.from(), filter.to());
        if (days.start() != null) {
            where.append(" AND created_at >= :start");
            params.put("start", days.start());
        }
        if (days.end() != null) {
            where.append(" AND created_at < :end");
            params.put("end", days.end());
        }
        if (filter.minTotal() != null) {
            where.append(" AND total >= :minTotal");
            params.put("minTotal", filter.minTotal());
        }
        if (filter.maxTotal() != null) {
            where.append(" AND total <= :maxTotal");
            params.put("maxTotal", filter.maxTotal());
        }
        List<String> words = words(filter.q());
        for (int i = 0; i < words.size(); i++) {
            // One LIKE per word, so every word must match and word order does not matter. No trigram index is kept (ADR-009: never chosen).
            where.append(" AND search_text LIKE :word").append(i);
            params.put("word" + i, "%" + words.get(i) + "%");
        }
        List<OrderResponse> orders = jdbc.sql("SELECT " + COLUMNS + " FROM orders" + where + NEWEST_FIRST
                        + " LIMIT :limit OFFSET :offset")
                .params(params)
                .param("limit", page.getPageSize())
                .param("offset", page.getOffset())
                .query((rs, row) -> detail(rs, List.of()))
                .list();
        long total = jdbc.sql("SELECT count(*) FROM orders" + where).params(params).query(Long.class).single();
        return PageResponse.from(new PageImpl<>(withLines(orders), page, total));
    }

    /**
     * The words of a search text, folded exactly as {@code search_text} was written (the database does it, so
     * the two cannot drift) and escaped for LIKE. Escaping comes after folding because unaccent itself can
     * produce a percent sign.
     */
    private List<String> words(@Nullable String q) {
        if (q == null) {
            return List.of();
        }
        String printable = q.replaceAll("\\p{Cntrl}", " ");
        String folded = jdbc.sql("SELECT lower(unaccent(normalize(:q, NFC)))").param("q", printable)
                .query(String.class).single();
        return Arrays.stream(folded.split("\\s+"))
                .filter(word -> !word.isEmpty())
                .map(word -> word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"))
                .toList();
    }

    /** One query for the lines of every order in the list, not one per order. */
    private List<OrderResponse> withLines(List<OrderResponse> orders) {
        if (orders.isEmpty()) {
            return orders;
        }
        Map<UUID, List<LineResponse>> byOrder = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT order_id, product_id, product_name, unit_price, quantity
                        FROM order_lines WHERE order_id IN (:ids) ORDER BY order_id, position""")
                .param("ids", orders.stream().map(OrderResponse::id).toList())
                .query(rs -> {
                    int quantity = rs.getInt("quantity");
                    var unitPrice = rs.getBigDecimal("unit_price");
                    byOrder.computeIfAbsent(rs.getObject("order_id", UUID.class), id -> new ArrayList<>())
                            .add(new LineResponse(rs.getObject("product_id", UUID.class),
                                    rs.getString("product_name"), unitPrice, quantity,
                                    unitPrice.multiply(java.math.BigDecimal.valueOf(quantity))));
                });
        return orders.stream().map(order -> new OrderResponse(order.id(), order.checkoutId(), order.flashSaleId(),
                order.shopId(), order.shopName(), order.status(), order.cancelReason(), order.total(),
                order.paymentDeadline(), order.paymentFailure(), order.trackingCode(), order.createdAt(),
                order.updatedAt(), byOrder.getOrDefault(order.id(), List.of()))).toList();
    }

    private static OrderSummary summary(ResultSet rs) throws SQLException {
        return new OrderSummary(rs.getObject("order_id", UUID.class), rs.getObject("checkout_id", UUID.class),
                rs.getObject("flash_sale_id", UUID.class), rs.getObject("shop_id", UUID.class),
                rs.getString("shop_name"), rs.getString("status"), rs.getString("cancel_reason"),
                rs.getBigDecimal("total"), instant(rs, "payment_deadline"), rs.getString("payment_failure"),
                rs.getString("tracking_code"), instant(rs, "created_at"));
    }

    private static OrderResponse detail(ResultSet rs, List<LineResponse> lines) throws SQLException {
        return new OrderResponse(rs.getObject("order_id", UUID.class), rs.getObject("checkout_id", UUID.class),
                rs.getObject("flash_sale_id", UUID.class), rs.getObject("shop_id", UUID.class),
                rs.getString("shop_name"), rs.getString("status"), rs.getString("cancel_reason"),
                rs.getBigDecimal("total"), instant(rs, "payment_deadline"), rs.getString("payment_failure"),
                rs.getString("tracking_code"), instant(rs, "created_at"), instant(rs, "updated_at"), lines);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
