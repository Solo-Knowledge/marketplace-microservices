package com.marketplace.orderquery;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Component;

/**
 * Applies one order event to the read model. Runs in the caller's transaction. Every statement tolerates a
 * repeat or an older event, so replays and reordering end in the same rows.
 */
@Component
class OrderProjection {

    private final NamedParameterJdbcTemplate jdbc;

    OrderProjection(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void apply(String eventType, OrderEvent event) {
        String names = event.lines().stream().map(OrderEvent.Line::productName).collect(Collectors.joining("\n"));
        MapSqlParameterSource order = new MapSqlParameterSource()
                .addValue("orderId", event.orderId())
                .addValue("checkoutId", event.checkoutId())
                .addValue("flashSaleId", event.flashSaleId())
                .addValue("buyerId", event.buyerId())
                .addValue("shopId", event.shopId())
                .addValue("shopName", event.shopName())
                .addValue("sellerId", event.sellerId())
                .addValue("status", event.status())
                .addValue("cancelReason", event.cancelReason())
                .addValue("total", event.total())
                .addValue("paymentDeadline", utc(event.paymentDeadline()))
                .addValue("paymentFailure", event.paymentFailure())
                .addValue("trackingCode", event.trackingCode())
                .addValue("createdAt", utc(event.createdAt()))
                .addValue("updatedAt", utc(event.updatedAt()))
                .addValue("version", event.version())
                .addValue("names", names);

        // 1. the newest version wins; an older event leaves the row alone
        jdbc.update("""
                INSERT INTO orders (order_id, checkout_id, flash_sale_id, buyer_id, shop_id, shop_name, seller_id,
                    status, cancel_reason, total, payment_deadline, payment_failure, tracking_code, created_at,
                    updated_at, version, search_text)
                VALUES (:orderId, :checkoutId, :flashSaleId, :buyerId, :shopId, :shopName, :sellerId,
                    :status, :cancelReason, :total, :paymentDeadline, :paymentFailure, :trackingCode, :createdAt,
                    :updatedAt, :version, lower(unaccent(normalize(:names, NFC))))
                ON CONFLICT (order_id) DO UPDATE SET status = excluded.status,
                    cancel_reason = excluded.cancel_reason, payment_deadline = excluded.payment_deadline,
                    payment_failure = excluded.payment_failure, tracking_code = excluded.tracking_code,
                    updated_at = excluded.updated_at, version = excluded.version
                WHERE orders.version < excluded.version
                """, order);

        // 2. lines never change after checkout
        List<OrderEvent.Line> lines = event.lines();
        SqlParameterSource[] lineParams = new SqlParameterSource[lines.size()];
        for (int i = 0; i < lineParams.length; i++) {
            OrderEvent.Line line = lines.get(i);
            lineParams[i] = new MapSqlParameterSource()
                    .addValue("orderId", event.orderId())
                    .addValue("position", i)
                    .addValue("productId", line.productId())
                    .addValue("productName", line.productName())
                    .addValue("unitPrice", line.unitPrice())
                    .addValue("quantity", line.quantity());
        }
        jdbc.batchUpdate("""
                INSERT INTO order_lines (order_id, position, product_id, product_name, unit_price, quantity)
                VALUES (:orderId, :position, :productId, :productName, :unitPrice, :quantity)
                ON CONFLICT (order_id, position) DO NOTHING
                """, lineParams);

        // 3. every event is history, even one older than the row
        jdbc.update("""
                INSERT INTO order_timeline (order_id, version, event_type, status, cancel_reason, payment_failure,
                    tracking_code, occurred_at)
                VALUES (:orderId, :version, :eventType, :status, :cancelReason, :paymentFailure, :trackingCode,
                    :updatedAt)
                ON CONFLICT (order_id, version) DO NOTHING
                """, order.addValue("eventType", eventType));

        // 4. only for OrderPaid
        if ("OrderPaid".equals(eventType)) {
            jdbc.update("UPDATE orders SET paid_at = :updatedAt WHERE order_id = :orderId AND paid_at IS NULL",
                    Map.of("updatedAt", utc(event.updatedAt()), "orderId", event.orderId()));
        }
    }

    /** The PostgreSQL driver does not take an {@link Instant} as a parameter. */
    private static @Nullable OffsetDateTime utc(@Nullable Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
