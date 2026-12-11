# Task 2 report: payment calls wallet-provider, resends the same merchantTxnId, backoff

Status: DONE
Commit: 06bfc6c feat(payment): charge through the wallet provider and resend the same merchantTxnId until it answers

## What changed (payment-service only)
- pom.xml: + spring-boot-starter-restclient; + wiremock-spring-boot (test).
- application.yml: spring.http.serviceclient.wallet.{base-url ${WALLET_URL:http://localhost:8085}, connect-timeout 1s,
  read-timeout 2s, default-header.X-Api-Key ${WALLET_API_KEY:wallet-dev-key}}; marketplace.payment.max-backoff 30s;
  spring.http.clients.imperative.factory: jdk (same as order-service, so tests and prod use one client).
- New: WalletClient (@PostExchange, DebitRequest/DebitAnswer records), WalletClientConfig (@ImportHttpServices group "wallet"),
  HttpWallet (Wallet impl; mapping per the answer table).
- WalletAnswer: + Rejected(String detail).
- PaymentAttempt: + NEEDS_REVIEW, + getTries(); removed succeed()/fail()/isPending().
- PaymentAttemptRepository: + settle(id, status, failureReason) and retryAfter(id, seconds), both @Modifying native, guarded by status='PENDING'.
- AttemptRunner: static backoff(tries, max) (exponent clamped to [0,30] before 1L<<exp, then min with max);
  runDue calls wallet outside tx; answer -> settle(); RuntimeException -> retryAfter(backoff) in short tx, WARN (401: ERROR "wrong wallet API key").
  settle(id, answer) package-private, own tx, returns true only when the UPDATE hit 1 row; only then appends outbox. Rejected -> NEEDS_REVIEW,
  detail cut to 64 chars, ERROR with attemptId and orderId, no outbox.
- FakeWallet deleted. PaymentAttemptTests: runner tests removed, spy removed, wallet base-url=http://localhost:1; 4 consumer tests remain.

## Decisions / deviations
- default-header property binds fine (apiKeyAndBodyAreSent sees X-Api-Key: wallet-dev-key); fallback configurer not needed.
- Extra bean in WalletClientConfig: ClientHttpRequestFactoryBuilderCustomizer<JdkClientHttpRequestFactoryBuilder> forcing HTTP/1.1.
  Without it the JDK HttpClient offers an h2c upgrade on POST and WireMock's Jetty answers RST_STREAM ("Received RST_STREAM: Protocol error"),
  request body arrives empty. Not in the brief; it affects only the JDK client built by Boot for this app.
- 200 with empty body (null DebitAnswer) is treated as unreadable -> thrown -> retried (safe, same id).
- Unknown/null status detail stored as "UNKNOWN_STATUS <status>"; 4xx detail as "HTTP <code>".
- "No event" checks in WalletCallTests use the outbox table (count by aggregateid) instead of waiting on Kafka; positive checks read payment-events from Kafka.

## TDD evidence
RED (after Step 1 deps/config, before implementation):
  ./mvnw -B -q -pl payment-service -am test -Dtest='WalletCallTests' -Dsurefire.failIfNoSpecifiedTests=false
  -> COMPILATION ERROR: WalletCallTests.java:[231,33] cannot find symbol: method backoff(int,java.time.Duration) in AttemptRunner
     (also settle(...) at 244/245).
First run after implementation: 7/15 failed, all because the request body was empty (h2c upgrade issue above). Fixed with the HTTP/1.1 customizer.
GREEN: WalletCallTests Tests run: 15, Failures: 0, Errors: 0.
  Logs confirm paths: WARN tries 1/2/3 "trying again in PT1S/PT2S/PT4S"; ERROR "UNKNOWN_STATUS MAYBE"; ERROR "HTTP 409"; ERROR "wrong wallet API key".

Step 5: ./mvnw -B -pl payment-service -am verify -> BUILD SUCCESS
  common: 19 tests pass; payment: PaymentAttemptTests 4 + WalletCallTests 15 = 19 pass.
grep -rn "10000\|FakeWallet" payment-service/src -> empty.

## Concerns
- compose/Dockerfile do not yet pass WALLET_URL/WALLET_API_KEY to payment-service (expected in Task 3; defaults point to localhost:8085, which is wrong inside Compose).
- An attempt in NEEDS_REVIEW leaves its order waiting with no message; resolution is manual by design.
