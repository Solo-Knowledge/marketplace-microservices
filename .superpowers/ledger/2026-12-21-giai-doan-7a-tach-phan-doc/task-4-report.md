# Task 4 report
Status: DONE.
Red run (./mvnw -B -pl web test): 4 failures - CartPageTests.checkout_pendingOrder_pollsItsStatus, FlashSalePageTests.buyNow_redirectsToTheOrder, OrderPageTests.placedOrder_notInTheReadModelYet_showsWaitingPageThatReloads, OrderPageTests.statusPoll_orderNotInTheReadModelYet_changesNothing. (placedOrder_stillMissingAfterTenTries, _found, _apiDown already passed: current behaviour.)
Green: 100 tests, 0 failures.
Notes: CartPageTests had no existing "Xem đơn" test, so the link assertion was added to checkout_pendingOrder_pollsItsStatus. Waiting for placed 1..9; the 10th miss is a real 404.
Needs a human in a browser: Refresh-header reload loop visible on the waiting page; HTMX 204 leaves badge polling.
