# Task 2 report
Status: DONE. Commit 4177792.
RED: ShopSummaryTests, 12 of 13 failed (endpoint missing; only the 401/403 test passed). GREEN: ShopSummaryTests 13/13; full run of order-query-service (50), gateway (37), common (37): BUILD SUCCESS.
Files: order-query-service main: ShopSummaries, SummaryDtos, DayRange (forSummary, days), OrderController (summary endpoint); test ShopSummaryTests; gateway GatewayRoutingTests (summary path with query string).
Notes: paid = paid_at set (even if the order was cancelled later); topProducts revenue = sum(unit_price*quantity). README skipped per instructions.
