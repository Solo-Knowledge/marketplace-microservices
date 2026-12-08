-- Orders the caller has released. A reserve that arrives late, after its order gave up and
-- released, finds the order here and holds nothing.
CREATE TABLE released_orders (
    order_id    UUID        PRIMARY KEY,
    released_at TIMESTAMPTZ NOT NULL
);
