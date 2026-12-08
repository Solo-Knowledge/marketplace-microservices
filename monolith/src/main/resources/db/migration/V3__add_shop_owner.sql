-- Shops created before authentication existed get a placeholder owner nobody can log in as.
ALTER TABLE shops ADD COLUMN owner_id VARCHAR(64) NOT NULL DEFAULT 'legacy';
ALTER TABLE shops ALTER COLUMN owner_id DROP DEFAULT;
CREATE INDEX idx_shops_owner ON shops (owner_id);
