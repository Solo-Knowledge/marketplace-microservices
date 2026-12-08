-- No foreign key to products: inventory and catalog must stay separable.
CREATE TABLE stock_items (
    product_id UUID        PRIMARY KEY,
    shop_id    UUID        NOT NULL,
    available  INT         NOT NULL CONSTRAINT ck_stock_available CHECK (available >= 0),
    reserved   INT         NOT NULL DEFAULT 0 CONSTRAINT ck_stock_reserved CHECK (reserved >= 0),
    version    BIGINT      NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);
