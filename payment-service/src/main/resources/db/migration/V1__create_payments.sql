-- amount is wider than a product price: it is a sum of price x quantity.
CREATE TABLE payments (
    id             UUID          PRIMARY KEY,
    order_id       UUID          NOT NULL CONSTRAINT uk_payments_order UNIQUE,
    buyer_id       VARCHAR(64)   NOT NULL,
    amount         NUMERIC(19,2) NOT NULL CONSTRAINT ck_payments_amount CHECK (amount > 0),
    status         VARCHAR(16)   NOT NULL,
    decline_reason VARCHAR(200),
    created_at     TIMESTAMPTZ   NOT NULL
);
