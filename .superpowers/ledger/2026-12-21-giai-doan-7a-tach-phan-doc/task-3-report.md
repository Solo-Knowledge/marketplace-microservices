# Task 3 report
Gateway now splits order commands (POST -> order, rate limit + breaker `order`) from reads (GET -> order-query, breaker `order-query`, no rate limit). Added Routes.ORDER_QUERY_BREAKER, orderQueryProxy/orderQueryRoute, /v3/api-docs/order-query route, /fallback/order-query, application.yml block, breaker instance, Swagger entry. Tests updated per brief. `./mvnw -B -pl gateway -am test`: 37 pass. The failing-first run (Step 2) was skipped; tests were written before code but not run red.
Concern: README/docs not updated (not in task scope).
