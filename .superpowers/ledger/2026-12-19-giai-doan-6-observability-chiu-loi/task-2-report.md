# Task 2 report: service token with timeout (D1)

Status: DONE_WITH_CONCERNS

## Changes (commit message "fix: fetching a service token times out instead of hanging with Keycloak")
- cart-service/src/test/java/com/marketplace/cart/CatalogStubs.java: added tokenEndpointHangs() (token stub, priority 1, fixed delay 8 s).
- cart-service/src/test/java/com/marketplace/cart/TokenEndpointTests.java (new): two tests as in the brief.
- Production code (ServiceToken, client configs) was already committed; unchanged.

## Deviation: AFTER_EACH instead of BEFORE_EACH dirtying
With BEFORE_EACH_TEST_METHOD the first draft was vacuous. @InjectWireMock injects into the test instance at
prepareTestInstance, before the "before" dirtying replaces the context, so the stubs landed on a stopped server
of the old context and the app's WireMock had no stubs (token 404, fast degrade; both tests were green in
~100-365 ms even with the OLD code). Fix: @DirtiesContext(AFTER_EACH_TEST_METHOD) plus a unique property
(test.fresh-token=true) so the first test has its own, uncached context.

## RED (Step 2): token client reverted to Spring Security default (.clientCredentials() without accessTokenResponseClient)
Run: ./mvnw -B -pl cart-service -am test -Dtest=TokenEndpointTests -Dsurefire.failIfNoSpecifiedTests=false
- Tests run: 2, Failures: 2.
- cartStillOpensWithoutDetails: expected detailsUnavailable true but was false (the call waited for the 8 s token, then succeeded). Test time 10.2 s.
- addingAProductAnswers503: expected 503 but was 200 (same wait). Test time 8.5 s.
Evidence for D1: the suspicion in journal 5a is CONFIRMED. With the default token client, a hanging Keycloak blocks the
call about 8 s (the full stub delay), far beyond the 2 s read timeout of the catalog call itself, because the timeout
of the call does not cover the token fetch. (Times are the surefire per-test times; exact in-test elapsed was not
captured because the assertion failed first.) Code restored; git diff on production code empty.

## GREEN
- TokenEndpointTests with real code: 2 passed.
- ./mvnw -B -pl cart-service,inventory-service,order-service,notification-service -am test: BUILD SUCCESS
  (cart 38, order 94, all green; common, inventory, notification SUCCESS).

## Concerns
- Test method time with real code is ~4-6 s each, mostly context restart per test.
