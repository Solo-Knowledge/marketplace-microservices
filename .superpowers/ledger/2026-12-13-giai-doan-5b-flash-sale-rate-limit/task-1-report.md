# Task 1 report

RED: `./mvnw -B -o -pl inventory-service -am verify -Dtest='FlashSaleApiTests,FlashSaleClockTests' -Dsurefire.failIfNoSpecifiedTests=false`
-> BUILD FAILURE, test compilation errors (cannot find symbol FlashSale / FlashSaleRepository).

GREEN: same command -> Tests run: 13, Failures: 0, Errors: 0; BUILD SUCCESS.
Full: `./mvnw -B -o -pl inventory-service -am verify` -> inventory-service 48 tests, 0 failures; common 19; BUILD SUCCESS.

Notes:
- NoClaimStrategy is a plain @Component: @ConditionalOnMissingBean on a scanned component left the context without a ClaimStrategy bean
  (FlashSaleClock failed to start). Task 2 deletes the class, so the condition is not needed.
- requireOwner includes the ownership check (403) as well as 404/503.
- Clock runs the end pass before the open pass, so an already-over sale is never opened; each sale has its own transaction.
- Past/inverted time windows are checked after requireOwner (so 403/404 take precedence).
