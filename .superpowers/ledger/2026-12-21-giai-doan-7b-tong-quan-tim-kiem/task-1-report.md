# Task 1 report

Done: DayRange, OrderFilter, TimelineEntry/BuyerOrderResponse (OrderDtos), OrderViews.forSeller(filter) + timeline in oneForBuyer, controller uses @Valid @ModelAttribute @ParameterObject OrderFilter, minTotal>maxTotal -> 400.

RED: OrderApiTests 2 failures (timeline), SellerSearchTests 7 failures before implementation.
GREEN: OrderApiTests 15, SellerSearchTests 10, OrderProjectionTests 12 pass (module tests with -am; common 37 pass in an earlier full run).

Notes: tests use URI.create (not a URI template) so percent-encoded queries are not double-encoded. Search words are folded by the database with the same expression as search_text; escaping happens after.
Files: order-query-service/src/main/java/com/marketplace/orderquery/{DayRange,OrderFilter,OrderDtos,OrderViews,OrderController}.java; tests OrderApiTests, SellerSearchTests.
Concerns: none. README untouched (Task 7).
