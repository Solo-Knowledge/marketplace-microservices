# Task 2 report: shipping-service

Status: DONE

## Implemented
New module `shipping-service` (port 8086, DB `shipping`), registered in root pom. SellerConfirmedListener (INSERT ... ON CONFLICT DO NOTHING via idempotent consumer, reads only orderId), ShipmentJob.runDue (per shipment one tx: `SELECT ... FOR UPDATE SKIP LOCKED LIMIT 1`, conditional UPDATE `WHERE status = old`, outbox append only if the update hit; up to 50 per run), V1 migration with shipments + outbox + processed_messages, health-only security, config props per Global Constraints.

## Tests
`./mvnw -B -pl shipping-service -am verify`: BUILD SUCCESS; common 19 tests, ShippingTests 7/7 pass (all brief-listed tests).

## TDD
RED: with ShippingTests present and main classes absent, testCompile failed (`cannot find symbol class ShipmentJob`). GREEN: after adding classes, 7/7 pass. Note: impl was drafted first, then temporarily moved away to capture RED.

## Files
pom.xml; shipping-service/{pom.xml, application.yml, V1__create_shipments.sql, ShippingApplication, MessagingConfig, SecurityConfig, Shipment, ShipmentRepository, SellerConfirmedListener, ShipmentJob, ShippingTests, TestcontainersConfiguration}.

## Self-review / concerns
- Candidate row is locked one at a time (loop of per-row transactions), so two runners never hold overlapping locks and cannot deadlock.
- Dockerfile / postgres init / Compose / CI not touched (Task 5).
- Spring Boot JSON ignores unknown snapshot fields (test sends an unknown field and nested objects).
