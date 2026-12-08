-- Foreign keys stay inside the module: shop and product ids refer to other modules' tables.
CREATE TABLE orders (
    id            UUID          PRIMARY KEY,
    checkout_id   UUID          NOT NULL,
    buyer_id      VARCHAR(64)   NOT NULL,
    shop_id       UUID          NOT NULL,
    status        VARCHAR(20)   NOT NULL,
    cancel_reason VARCHAR(20),
    total         NUMERIC(19,2) NOT NULL CONSTRAINT ck_orders_total CHECK (total > 0),
    version       BIGINT        NOT NULL,
    created_at    TIMESTAMPTZ   NOT NULL,
    updated_at    TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_orders_buyer ON orders (buyer_id, created_at DESC);
CREATE INDEX idx_orders_shop ON orders (shop_id, created_at DESC);

CREATE TABLE order_lines (
    id           UUID          PRIMARY KEY,
    order_id     UUID          NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    product_id   UUID          NOT NULL,
    product_name VARCHAR(200)  NOT NULL,
    unit_price   NUMERIC(14,2) NOT NULL,
    quantity     INT           NOT NULL CONSTRAINT ck_order_lines_quantity CHECK (quantity > 0)
);
CREATE INDEX idx_order_lines_order ON order_lines (order_id);
