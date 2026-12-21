-- The order lists are served by order-query-service; nothing here reads by buyer or by shop any more.
DROP INDEX idx_orders_buyer;
DROP INDEX idx_orders_seller_shop;
