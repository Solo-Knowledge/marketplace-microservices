-- Trusted extensions: the database owner may create them. pg_trgm is for the seller search.
CREATE EXTENSION IF NOT EXISTS unaccent;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Everything here is a copy built from order-events: it can be truncated and replayed at any time.
CREATE TABLE orders (
    order_id         UUID          PRIMARY KEY,
    checkout_id      UUID,
    flash_sale_id    UUID,
    buyer_id         VARCHAR(64)   NOT NULL,
    shop_id          UUID          NOT NULL,
    shop_name        VARCHAR(100),
    seller_id        VARCHAR(64)   NOT NULL,
    status           VARCHAR(32)   NOT NULL,   -- as sent: a status this service does not know is kept
    cancel_reason    VARCHAR(32),
    total            NUMERIC(19,2) NOT NULL,
    payment_deadline TIMESTAMPTZ,
    payment_failure  VARCHAR(64),
    tracking_code    VARCHAR(64),
    created_at       TIMESTAMPTZ   NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL,
    version          BIGINT        NOT NULL,
    paid_at          TIMESTAMPTZ,              -- when OrderPaid happened; never cleared
    search_text      TEXT          NOT NULL    -- product names, one per line, lower case, no accents
);
CREATE INDEX idx_orders_buyer ON orders (buyer_id, created_at DESC, order_id);
CREATE INDEX idx_orders_seller_shop ON orders (seller_id, shop_id, created_at DESC, order_id);

CREATE TABLE order_lines (
    order_id     UUID          NOT NULL REFERENCES orders (order_id) ON DELETE CASCADE,
    position     INT           NOT NULL,
    product_id   UUID          NOT NULL,
    product_name VARCHAR(200)  NOT NULL,
    unit_price   NUMERIC(14,2) NOT NULL,
    quantity     INT           NOT NULL,
    PRIMARY KEY (order_id, position)
);

CREATE TABLE order_timeline (
    order_id        UUID        NOT NULL REFERENCES orders (order_id) ON DELETE CASCADE,
    version         BIGINT      NOT NULL,
    event_type      VARCHAR(64) NOT NULL,
    status          VARCHAR(32) NOT NULL,
    cancel_reason   VARCHAR(32),
    payment_failure VARCHAR(64),
    tracking_code   VARCHAR(64),
    occurred_at     TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (order_id, version)
);

CREATE TABLE processed_messages (
    message_id   UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
