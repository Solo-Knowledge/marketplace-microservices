CREATE TABLE shops (
    id         UUID         PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    slug       VARCHAR(50)  NOT NULL CONSTRAINT uk_shops_slug UNIQUE,
    owner_id   VARCHAR(64)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_shops_owner ON shops (owner_id);

-- ProductService recognises fk_products_shop by name: keep it when changing this table.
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
