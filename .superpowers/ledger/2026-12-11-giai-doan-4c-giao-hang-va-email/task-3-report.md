# Task 3 report: notification-service and Keycloak client

## Implemented
- New module `notification-service` (port 8087, DB `notification`), registered in root pom.xml.
- `OrderEventListener` (skips types not in the table before reading, validates orderId/buyerId -> InvalidMessageException, sends inside `IdempotentConsumer.process`), `Emails` (pure), `Recipients` (ConcurrentHashMap cache of found emails only; 404 or no email -> empty; other RestClientException / OAuth2AuthorizationException -> TransientFailureException), `KeycloakClient` + `KeycloakClientConfig` (copy of RemoteClientsConfig), `MessagingConfig` (ConsumerConfiguration + consumed(ORDER_EVENTS)), `SecurityConfig`, V1 migration with only `processed_messages`, application.yml per Global Constraints.
- MailException/MessagingException when sending -> TransientFailureException.
- Keycloak realm: client `marketplace-notification` (confidential, service accounts, no standard flow, secret notification-dev-secret, description "local development only") and user `service-account-marketplace-notification` with `realm-management: view-users`, no `service` role.

## TDD
- RED: tests (EmailsTests, NotificationTests, KeycloakStubs, Mailpit, TestcontainersConfiguration) written first; `mvnw -pl notification-service -am test -Dtest=...` failed with COMPILATION ERROR (Emails, OrderEvent missing) after dependencies resolved.
- GREEN: after implementation (one test-wiring fix: @Qualifier("mailpit") on the container bean) EmailsTests 9/9 and NotificationTests 10/10 pass.
- `./mvnw -B -pl notification-service -am verify`: BUILD SUCCESS (common 19, notification 19 tests).

## Files
pom.xml, keycloak/marketplace-realm.json, notification-service/** (pom, main: NotificationApplication, MessagingConfig, SecurityConfig, OrderEventListener, Emails, OrderEvent, Recipients, KeycloakClient, KeycloakClientConfig, application.yml, V1 migration; test: NotificationTests, EmailsTests, KeycloakStubs, Mailpit, TestcontainersConfiguration).

## Self-review / concerns
- Mailpit tag pinned as `axllent/mailpit:v1.27.10` in TestcontainersConfiguration.MAILPIT_IMAGE (pulled OK). Task 5 must use the same tag in compose, or update both to the latest at that time.
- Test mail host/port set through a DynamicPropertyRegistrar bean instead of @DynamicPropertySource (container is a bean).
- Seller email lookup uses `sellerId`; null sellerId skips the seller email with WARN.
- If the first of two drafts (OrderPaid) sends and the second fails transiently, the retry re-sends the first (rollback only covers the DB): accepted duplicate window, same class as the ADR-005 limit.
- Cache has no expiry, only positive results are cached (documented limit for the journal).
- The "dead-letter empty" assertions use a 3s read, so they are best-effort negative checks.
- Realm JSON not verified against a live Keycloak import (valid JSON only); Task 5 compose run will exercise it.

## Fix: review finding (emailLookups_areCached race)
`emailLookups_areCached` now stubs `b-cached` in WireMock before sending the first event, so a fast consumer can no longer see a 404.
Command: `./mvnw -B -pl notification-service -am test -Dtest=NotificationTests -Dsurefire.failIfNoSpecifiedTests=false`
Output: `Tests run: 10, Failures: 0, Errors: 0, Skipped: 0` / `BUILD SUCCESS` (the whole class, including `emailLookups_areCached`).
