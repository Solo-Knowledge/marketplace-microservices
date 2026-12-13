CREATE TABLE flash_sales (
    id         UUID          PRIMARY KEY,
    product_id UUID          NOT NULL,
    shop_id    UUID          NOT NULL,
    price      NUMERIC(14,2) NOT NULL CONSTRAINT ck_flash_sales_price CHECK (price > 0),
    quota      INT           NOT NULL CONSTRAINT ck_flash_sales_quota CHECK (quota BETWEEN 1 AND 1000),
    remaining  INT           NOT NULL CONSTRAINT ck_flash_sales_remaining CHECK (remaining >= 0),
    starts_at  TIMESTAMPTZ   NOT NULL,
    ends_at    TIMESTAMPTZ   NOT NULL,
    status     VARCHAR(16)   NOT NULL,
    version    BIGINT        NOT NULL,
    created_at TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_flash_sales_window CHECK (ends_at > starts_at)
);
-- At most one sale per product that is still to come or running (phase 5 design, 7.3).
CREATE UNIQUE INDEX uq_flash_sales_active_product ON flash_sales (product_id) WHERE status IN ('SCHEDULED', 'OPEN');
ALTER TABLE reservations ADD COLUMN flash_sale_id UUID, ADD COLUMN buyer_id VARCHAR(64);
