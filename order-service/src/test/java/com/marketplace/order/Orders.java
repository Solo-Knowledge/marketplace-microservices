package com.marketplace.order;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Creates orders in any status straight in the database, and reads back what was written to the outbox. */
record Orders(JdbcTemplate jdbc) {

    record OutboxRow(String topic, String key, String type, String payload) {

        <T> T read(String path) {
            return JsonPath.read(payload, path);
        }
    }

    void clean() {
        jdbc.execute("TRUNCATE order_lines, orders, checkouts, outbox");
    }

    /** An order with one line of 10.00, created now. */
    UUID insert(String buyerId, UUID shopId, String sellerId, OrderStatus status) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO orders (id, checkout_id, buyer_id, shop_id, shop_name, seller_id, status, total,
                                    version, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'Shop', ?, ?, 10.00, 0, clock_timestamp(), clock_timestamp())
                """, id, UUID.randomUUID(), buyerId, shopId, sellerId, status.name());
        jdbc.update("""
                INSERT INTO order_lines (id, order_id, product_id, product_name, unit_price, quantity)
                VALUES (?, ?, ?, 'Product', 10.00, 1)
                """, UUID.randomUUID(), id, UUID.randomUUID());
        return id;
    }

    int count() {
        return jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class);
    }

    List<OutboxRow> outbox() {
        return jdbc.query("SELECT aggregatetype, aggregateid, type, payload::text FROM outbox ORDER BY seq",
                (rs, row) -> new OutboxRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)));
    }

    List<OutboxRow> outbox(String type) {
        return outbox().stream().filter(row -> row.type().equals(type)).toList();
    }
}
