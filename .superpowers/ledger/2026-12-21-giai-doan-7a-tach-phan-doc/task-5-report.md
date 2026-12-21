# Task 5 report
Status: DONE. Commit: refactor(order): drop the order reads, order-query serves them.
- Red first: OrderApiTests.orderReads_areNotServedHere failed (200 instead of 403), then passed after removal.
- Removed GET mappings, service/repository read methods, OrderSummary, GET security rules, spring.data.web.pageable; added V8__drop_read_indexes.sql (highest before was V7).
- Tests: removed read tests; flashSaleOrder_announcesItsSale (outbox OrderPlaced flashSaleId); getOrder_showsTrackingCode dropped because dispatched_movesToShipping... already asserts trackingCode in OrderShipped; unused MockMvc removed from ShippingSagaTests.
- `./mvnw -B verify` all 13 modules: BUILD SUCCESS.
