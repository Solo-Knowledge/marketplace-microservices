# Task 1 report: Order consumes shipping-events

Status: DONE

## Implemented
- Topics.SHIPPING_EVENTS; OrderStatus SHIPPING/DELIVERED; Order.shipped/delivered (ConflictException on wrong state, delivered keeps an existing trackingCode); getTrackingCode.
- V4__add_tracking_code.sql; trackingCode in OrderSnapshot, OrderSummary, OrderResponse (placed before lines/createdAt as brief says).
- OrderService.shipmentDispatched/shipmentDelivered: @Transactional, state checked first, WARN + return when unknown/wrong state.
- ShipmentListener (InvalidMessageException on missing orderId, or blank trackingCode for Dispatched only); SHIPPING_EVENTS added to consumedTopics().
- Tests: ShippingSagaTests (7), helper ShipmentEvents.

## TDD
- RED: ShippingSagaTests compiled (tests use string statuses) but all 7 failed at runtime (Tests run: 7, Failures: 1, Errors: 6; no listener/topic/column).
- GREEN: ShippingSagaTests 7/7 pass.
- Full `./mvnw -B -pl common,order-service verify`: 86 tests, 0 failures, 0 errors, 1 skipped (pre-existing skip, not from this task). Docker was available; all ran.

## Concerns
- Delivered with blank trackingCode is accepted (brief only requires it for Dispatched); the code then stays null.
- Test deadLettered() waits ~4s per call for absence; fine.
