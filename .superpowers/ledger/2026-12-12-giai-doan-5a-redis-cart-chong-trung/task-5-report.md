# Task 5 report
RED: `./mvnw -pl gateway,web -am verify -Dtest='GatewayRoutingTests,CartPageTests'` -> gateway 14 run, 2 failures (cartPaths_goToTheCartService, cartApiDocs_areRouted); web not reached (reactor stopped).
GREEN: `./mvnw -B -pl gateway,web -am verify` -> gateway 16 tests, web 75 tests, BUILD SUCCESS.
Changes: Routes.cartRoute (before monolith, no breaker), cart-api-docs, application.yml cart url + swagger entry; ApiDtos.Cart(version, items, total nullable, detailsUnavailable); cart.html detailsUnavailable branch (message, 8-char productId, quantity input, dashes); test helper cartJson now includes version/detailsUnavailable; keycloak client marketplace-cart + service account user.
