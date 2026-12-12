# Task 4 report
- Deleted cart package (main+test); added V13__drop_cart.sql (highest prior was V12).
- Removed Kafka deps (starter, testcontainers-kafka, starter-kafka-test), spring.kafka, KafkaContainer.
- SecurityConfig: removed /api/cart/** rule and unused BUYER constant. Kept /internal/** (SERVICE) because catalog's InternalProductController uses it; there was no separate /internal/carts rule.
- OpenApiConfig: "Marketplace monolith: catalog", phase-5.
- No other Kafka/processed_messages users in the monolith (only the cart listener). No cart refs in SecurityTests/Modulith tests.
- `./mvnw -B -pl monolith -am verify`: BUILD SUCCESS, monolith 64 tests pass.
