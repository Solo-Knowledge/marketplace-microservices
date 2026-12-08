-- Stock and payments moved to the inventory and payment services, each with its own database.
-- Existing rows are not migrated: demo data is recreated with scripts/seed-demo.sh.
DROP TABLE reservations, stock_items, payments;

-- Publications of ProductCreated for the inventory listener that no longer exists.
DELETE FROM event_publication WHERE listener_id LIKE '%inventory%';

-- INVENTORY_UNAVAILABLE is 21 characters.
ALTER TABLE orders ALTER COLUMN cancel_reason TYPE VARCHAR(32);
