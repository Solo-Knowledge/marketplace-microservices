# Task 3 report

Done: order timeline on buyer order page (+ OOB refresh on status poll when status moved), seller order search form (q, from, to, minTotal, maxTotal, status), strict encoding in PageLinks, rejected-filter handling via form-error.

RED: first run of new tests failed to compile (missing TimelineEntry, OrderLabels.event, etc.). GREEN: `./mvnw -B -pl web -am test` -> 112 tests, 0 failures. Two test-side fixes during GREEN (expected raw-encoded q in queryParam matcher; order of mock expectations).

Files: web/.../PageLinks, api/{ApiDtos,MarketplaceApi,OrderLabels}, seller/SellerOrderController, buyer/OrderPageController (comment only), templates buyer/order.html, seller/orders.html; tests ApiJson, OrderLabelsTests, OrderPageTests, SellerOrderPageTests, PageLinksTests (new).

Concerns: none blocking. Needs a human in a browser: layout of the 2x3 filter grid, and the timeline OOB swap while an order progresses (HTMX behaviour not covered by MockMvc). Note: the timeline section is also swapped when status moves only to a state with the same label set; unchanged status sends nothing.
