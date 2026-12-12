-- One row per checkout that created orders: what makes a second checkout of the same cart, or a resent
-- request with the same Idempotency-Key, return the first one's orders (phase 5 design, 4.5 and 7.2).
CREATE TABLE checkouts (
    checkout_id     UUID         PRIMARY KEY,
    buyer_id        VARCHAR(64)  NOT NULL,
    cart_version    BIGINT       NOT NULL,
    idempotency_key VARCHAR(100),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_checkouts_cart_version UNIQUE (buyer_id, cart_version),
    CONSTRAINT uq_checkouts_idempotency_key UNIQUE (buyer_id, idempotency_key)
);
ALTER TABLE orders ADD COLUMN cart_version BIGINT;
CREATE INDEX idx_orders_checkout ON orders (checkout_id);
