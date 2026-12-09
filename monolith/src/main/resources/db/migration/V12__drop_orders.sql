-- Orders moved to the order service (its own database). No data is carried over.
DROP TABLE order_lines, orders;
