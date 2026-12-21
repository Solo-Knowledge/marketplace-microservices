# Task 1 report
Status: DONE_WITH_CONCERNS
- GREEN: `./mvnw -B -pl order-query-service -am test -Dtest=OrderProjectionTests ...` -> 12 tests, 0 failures. `docker build --build-arg MODULE=order-query-service` succeeded.
- RED not observed as a separate run: main classes were written in the same pass as the tests; the first run already compiled and had 3 test-side errors (Timestamp cast), fixed.
- Files: order-query-service/{pom.xml, application.yml, V1__create_read_model.sql, OrderQueryApplication, MessagingConfig, SecurityConfig, OrderEvent, OrderEventListener, OrderProjection, tests}; root pom.xml, Dockerfile.
- Concerns: tests that check "nothing happened" use a marker order plus a 1 s sleep (keys may sit in different partitions); `spring-boot-data-commons` resolved fine.
