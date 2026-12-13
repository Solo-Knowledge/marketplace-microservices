ALTER TABLE orders ADD COLUMN flash_sale_id UUID;
-- One order per buyer per flash sale (phase 5 design, 7.2): a second "Buy now" returns the first order.
CREATE UNIQUE INDEX uq_orders_flash_sale_buyer ON orders (flash_sale_id, buyer_id) WHERE flash_sale_id IS NOT NULL;
