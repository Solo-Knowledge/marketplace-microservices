# Fix wave report, phase 5a

Changes: Carts/Monolith map RestClientException to 503 (HttpClientErrorException rethrown unchanged); retry-exceptions += RestClientException, ignore-exceptions += HttpClientErrorException; cart-service Catalog wraps RestClientException (not 4xx) in CatalogUnavailableException. New tests with WireMock MALFORMED_RESPONSE_CHUNK (checkout cart body cut short, product details fail, cart view detailsUnavailable). Renamed checkout_monolithSlow... to checkout_cartServiceSlow... (it slows the cart). Deleted dead monolith CatalogApi/CatalogApiImpl/ProductSnapshot (no references in monolith src; only historical ADR-001/plans mention them). README, ADR-0004, gateway comment, journal and design doc updated.

Command: ./mvnw -B -pl cart-service,order-service,monolith,gateway -am verify
Output: BUILD SUCCESS (common, monolith, cart-service, order-service, gateway all SUCCESS; total 05:06 min). Gateway: Tests run: 16, Failures: 0, Errors: 0.
