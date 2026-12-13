# Task 7 report

## Changed
- V6__flash_sale_claims.sql (flash_sale_counters, flash_sale_claims).
- PgClaims (abstract, shared semantics, TransactionTemplate REQUIRED), PgPessimisticClaims (FOR UPDATE),
  PgOptimisticClaims (version check, new transaction per attempt, 503 after optimistic-attempts), PgAtomicClaims
  (UPDATE ... WHERE claimable > 0). application.yml: optimistic-attempts: 5.
- Tests: PgPessimisticClaimTests, PgOptimisticClaimTests (+ manyBuyersAtOnce_neverOversell_evenWhenSomeGiveUp), PgAtomicClaimTests.
- FlashSaleApiTests and FlashSaleClockTests TRUNCATE now include the two new FK tables.

## TDD
Tests written first; with the Pg* main classes moved away, test compile failed (cannot find symbol PgAtomicClaims etc.).
Then implemented. Found and fixed by the contract tests: (1) PgAtomic returned SOLD_OUT when another buyer created the
counter between the failed UPDATE and the check (now loops); (2) optimistic exact-count contract test needs no give-ups.

## Result
`./mvnw -B -pl inventory-service -am verify`: BUILD SUCCESS, inventory 111 tests, 0 failures (Docker available).

## Concerns
- PgOptimisticClaimTests sets optimistic-attempts=11 so the inherited exact-count contract test (quota 10) cannot give up
  (a buyer loses a round only when another takes a slot). Consequently the 503 give-up path is not forced by any test;
  the new test accepts BUSY outcomes but does not require them.
- RedisErrorAdvice only maps Redis errors; PG pool failures would not give the "unavailable" 503 (out of scope).
- Optimistic test property in an out-of-brief position: TRUNCATE edits in two existing tests.

## Fix round 1
- Moved the give-up test out of PgOptimisticClaimTests into new PgOptimisticGiveUpTests (optimistic-attempts=1, 300 buyers, 50 threads,
  quota 10): asserts at least one 503 "The flash sale is busy, try again", CLAIMED <= 10, CLAIMED + claimable == 10, and claim rows == CLAIMED.
  The misleading comment in PgOptimisticClaimTests now points to it.
- PgOptimisticClaims.take reads claimable/version via a small row mapper instead of listOfRows casts.
- Command: ./mvnw -B -pl inventory-service -am verify -Dtest='PgOptimistic*Tests' -Dsurefire.failIfNoSpecifiedTests=false
  Output: PgOptimisticClaimTests 11 run, PgOptimisticGiveUpTests 1 run, 0 failures, BUILD SUCCESS.
