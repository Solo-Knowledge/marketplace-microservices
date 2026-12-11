# Task 4 report: Web shipping labels (phase 4c)

## Status
DONE. Commit `032c1fe` on branch `phase-4c` (not pushed).

## Implemented
- `OrderLabels.STATUSES`: added `SHIPPING` -> "Đang giao", `DELIVERED` -> "Đã giao" (8 pairs, within `Map.of` limit).
- `OrderLabels.inProgress`: true for `PENDING`, `RESERVED`, `PAYING`, `SELLER_CONFIRMED`, `SHIPPING`; false for `PAID`, `DELIVERED`, `CANCELLED`. Rewritten as a `switch`.
- `SellerOrderController.FILTERS`: added `"SHIPPING", "DELIVERED"` after `"SELLER_CONFIRMED"`.
- `ApiDtos.OrderDetail`: added `@Nullable String trackingCode` (after `paymentFailure`, before `createdAt`).
- `ApiDtos.CheckoutOrder`: added `trackingCode()` returning null. Needed because `buyer/order.html` `status-text` fragment is also rendered for checkout results (via the shared `status-badge` fragment), and Thymeleaf failed on `order.trackingCode` without it.
- `buyer/order.html` `status-text` fragment: `<span th:if="${order.trackingCode}" th:text="|· Mã vận đơn: ${order.trackingCode}|">`.

## Tests and TDD evidence
Tests written first (test-side changes):
- `OrderLabelsTests`: label assertions for SHIPPING/DELIVERED; `inProgress` test rewritten to the spec list.
- `OrderPageTests`: `shippingOrder_showsTrackingCode`, `deliveredOrder_showsTrackingCode`, `paidOrder_showsNoTrackingLine`.
- `SellerOrderPageTests`: `filterOffersShippingAndDelivered`.
- `ApiJson`: `orderDetailJson` gained an 8-arg overload with `trackingCode`; the 7-arg one delegates with null.
- `OrderPageTests.orderPage_withUnknownStatus_showsRawValue`: changed its JSON status from `SHIPPING` to `SOMETHING_NEW`. It used `SHIPPING` as the "unknown" value, which is now a known label, so it would have failed (see concerns).

RED: `./mvnw -B -pl web -am test` (before implementation): 6 failures
- OrderLabelsTests.inProgress_isTheStatusesThatStillMoveOnTheirOwn, OrderLabelsTests.statusLabels
- OrderPageTests.deliveredOrder_showsTrackingCode, shippingOrder_showsTrackingCode, orderPage_withUnknownStatus_showsRawValue (the last one because of my own unfixed JSON status; fixed before GREEN)
- SellerOrderPageTests.filterOffersShippingAndDelivered
- Tests run: 73, Failures: 6.

GREEN: after implementation, one extra failure appeared in CartPageTests (3 tests): TemplateProcessingException on `order.trackingCode` for `CheckoutOrder`. Fixed with the `CheckoutOrder.trackingCode()` accessor.

Final: `./mvnw -B -pl web -am verify` -> Tests run: 73, Failures: 0, Errors: 0; BUILD SUCCESS (run twice; the second after wrapping the FILTERS line).

## Files changed
- web/src/main/java/com/marketplace/web/api/ApiDtos.java
- web/src/main/java/com/marketplace/web/api/OrderLabels.java
- web/src/main/java/com/marketplace/web/seller/SellerOrderController.java
- web/src/main/resources/templates/buyer/order.html
- web/src/test/java/com/marketplace/web/ApiJson.java
- web/src/test/java/com/marketplace/web/api/OrderLabelsTests.java
- web/src/test/java/com/marketplace/web/buyer/OrderPageTests.java
- web/src/test/java/com/marketplace/web/seller/SellerOrderPageTests.java

## Self-review
- Labels, filters, and in-progress list match the brief verbatim; the tracking text is `Mã vận đơn: MP3F9A0C21BE` as required.
- Polling: `SELLER_CONFIRMED` and `SHIPPING` now poll every 3s on the buyer page (per spec 7.9 list). This is intended, but it means buyer pages with those statuses keep polling until DELIVERED/CANCELLED.
- The tracking line is shown for any non-null code, not gated on status. The brief's tests only require SHIPPING/DELIVERED to show it and PAID to omit it (PAID has no code in the test); the API is expected to send null before dispatch (shipping-service sets the code at dispatch).
- Thymeleaf `th:text` with `|...|` escapes HTML, so a code containing markup would be escaped.
- The seller filter option labels reuse `@labels.status`, so SHIPPING/DELIVERED show Vietnamese labels with no template change.

## Concerns
- Commit trailer: the brief asked for `Co-Authored-By: Claude Sonnet 5.5`, but the system attribution guidance asked for `Claude Haiku 5.5`. I followed the task brief (Sonnet). Change it if the other one is wanted.
- The existing test `orderPage_withUnknownStatus_showsRawValue` was edited (SHIPPING -> SOMETHING_NEW) because the brief's label change makes SHIPPING no longer unknown. This is a test-data change, not a behaviour change.
- `OrderDetail.trackingCode` is only the JSON field name; if task 1's API uses a different casing it would be silently null. Verified only against the brief's `trackingCode` name (the shipping-service test in the repo uses `trackingCode`).
- `.superpowers/` was not committed; only `web/` was staged.
