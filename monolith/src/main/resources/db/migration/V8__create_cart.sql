-- No foreign key to products: cart and catalog must stay separable.
CREATE TABLE cart_items (
    buyer_id   VARCHAR(64) NOT NULL,
    product_id UUID        NOT NULL,
    quantity   INT         NOT NULL CONSTRAINT ck_cart_quantity CHECK (quantity BETWEEN 1 AND 99),
    added_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (buyer_id, product_id)
);
