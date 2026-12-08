CREATE TABLE products (
    id          UUID          PRIMARY KEY,
    shop_id     UUID          NOT NULL CONSTRAINT fk_products_shop REFERENCES shops (id) ON DELETE RESTRICT,
    name        VARCHAR(200)  NOT NULL,
    description VARCHAR(2000),
    price       NUMERIC(14,2) NOT NULL CONSTRAINT ck_products_price_positive CHECK (price > 0),
    created_at  TIMESTAMPTZ   NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL
);
CREATE INDEX ix_products_shop_id ON products (shop_id);
