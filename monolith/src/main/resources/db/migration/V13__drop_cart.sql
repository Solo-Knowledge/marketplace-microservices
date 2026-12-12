-- The cart moved to the cart service (Redis), and with it the monolith's only Kafka listener.
DROP TABLE cart_items;
DROP TABLE processed_messages;
