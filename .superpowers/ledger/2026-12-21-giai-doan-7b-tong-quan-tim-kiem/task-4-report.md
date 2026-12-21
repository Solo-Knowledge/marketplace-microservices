# Task 4 report: shop overview for sellers

Done: all steps of the brief.

## RED / GREEN
- RED: `SellerOverviewPageTests` before the controller existed: 9 run, 8 failed (the buyer-denied test already passed because `/seller/**` is role-guarded).
- GREEN: `./mvnw -B -pl web -am test`: 121 tests, 0 failures, BUILD SUCCESS (9 new).

## Files
- New: `web/src/main/java/com/marketplace/web/seller/SellerOverviewController.java`, `web/src/main/resources/templates/seller/overview.html`, `web/src/test/java/com/marketplace/web/seller/SellerOverviewPageTests.java`
- Modified: `MarketplaceApi.java` (`getShopSummary`), `ApiDtos.java` (ShopSummary, Revenue, Day, TopProduct), test `ApiJson.java` (summaryJson, dayJson, topProductJson), templates `seller/{shops,orders,products}.html` (Tổng quan link).

## Decisions
- "Khoảng ngày qua hai năm" read as: from and to fall in different calendar years, so day labels become `dd/MM/yyyy`. Otherwise `dd/MM`.
- Days with `paidOrders == 0` are hidden; the bar maximum is the highest day total (falls back to 1 if none).
- On a rejected range (400/409/422) the typed dates are kept and no figures are shown. With no input, the form is filled from the API's `from`/`to`.
- Catalog 5xx: heading uses the shop id and shows `CATALOG_DOWN`, as the orders page does.
- I added a small empty-state line for no best sellers (not in the brief).

## Concerns (need a human in a browser)
- Narrow-screen layout of the day rows (flex-wrap with a progress bar min 8rem) and the status link line are untested visually.
- Pico `<progress>` styling and the `date` inputs were not checked in a browser.
- README not updated (Task 7).
