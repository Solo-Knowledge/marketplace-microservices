# Task 2 report

RED: `-Dtest=OrderApiTests` with no controller: 14 tests, 12 failures + 2 errors (HTTP status/404 mismatches, not fixture errors).
GREEN: `./mvnw -B -pl order-query-service -am test`: common 37 pass, order-query 26 pass (OrderApiTests 14, OrderProjectionTests 12). BUILD SUCCESS.

Files (order-query-service/src/main/java/com/marketplace/orderquery): OrderDtos, OrderStatus, OrderViews (JdbcClient), OrderController, OpenApiConfig, SecurityConfig (modified).
Tests: TestUsers, OrderApiTests.

Notes/concerns:
- lineTotal computed in OrderViews as unit_price * quantity (no column).
- Seller list loads lines with one `IN (:ids)` query; buyer detail reuses it.
- Test data loaded via OrderProjection.apply in TransactionTemplate; payload parsed with the autowired JsonMapper into OrderEvent.
- The old circuitBreakers actuator test was not ported (no breakers here).
- Sort param ignored by construction (ORDER BY created_at DESC, order_id); size cap relies on spring.data.web.pageable.max-page-size=100 from Task 1 application.yml.
