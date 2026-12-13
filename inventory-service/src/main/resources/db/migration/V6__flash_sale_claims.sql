-- The PostgreSQL claim strategies. The counter has its own table, not a column of flash_sales, so the Saga
-- updating remaining does not collide with the optimistic version of the counter.
CREATE TABLE flash_sale_counters (
    flash_sale_id UUID   PRIMARY KEY REFERENCES flash_sales (id),
    claimable     INT    NOT NULL CONSTRAINT ck_flash_sale_counters_claimable CHECK (claimable >= 0),
    version       BIGINT NOT NULL
);
CREATE TABLE flash_sale_claims (
    flash_sale_id UUID        NOT NULL REFERENCES flash_sales (id),
    buyer_id      VARCHAR(64) NOT NULL,
    status        VARCHAR(16) NOT NULL,
    claimed_at    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (flash_sale_id, buyer_id)
);
