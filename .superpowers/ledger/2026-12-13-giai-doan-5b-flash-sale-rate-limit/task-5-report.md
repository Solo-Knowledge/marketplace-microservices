# Task 5 report: Web flash sale box, "Mua ngay", seller form

Status: DONE_WITH_CONCERNS (concerns are about what only a browser can check, listed below)
Commit: 118a6c1 `feat(web): flash sale box with Buy now on the product page, a form for sellers, a label on orders`

## TDD

RED. I wrote the tests first and ran
`./mvnw -B -pl web verify -Dtest='ProductPageTests,FlashSalePageTests,SellerFlashSalePageTests,OrderPageTests,SellerProductPageTests'`.
20 tests failed, and every failure came from a missing feature:
- ProductPageTests: 5 failures (the 4 sale-box tests, plus `anyPage_rateLimited_showsTheTooFastMessage`).
- FlashSalePageTests: 8 of 8 failed. The status code was wrong because no handler existed, and the seller was not refused.
- SellerFlashSalePageTests: 5 of 5 failed.
- OrderPageTests: 1 failure, `order_fromAFlashSale_isLabelled`.
- SellerProductPageTests: 1 failure, the "Tạo flash sale" link.

GREEN. The same command passed: 54 tests, 0 failures. Then the full `./mvnw -B -pl web verify` gave BUILD SUCCESS with 95 tests, 0 failures, 0 errors.

## What was done

API client:
- `ApiException` gained `code()` (nullable), `isRateLimited()` and the constant `TOO_FAST`, which holds the 429 message.
- `ApiClientConfig` reads `code` from the ProblemDetail.
- `ApiErrorAdvice` shows the 429 message instead of the API's detail, on every page and for HTMX requests too.

DTOs and endpoints:
- New DTOs `FlashSale` (with `isOpen()` and `isScheduled()`) and `CreateFlashSale`.
- `OrderSummary` and `OrderDetail` gained `@Nullable UUID flashSaleId`.
- `MarketplaceApi` gained `listFlashSales`, `createFlashSale` and `buyNow`.

Product page:
- `ProductPageController` takes the first sale from the list. If the list is empty, or the call throws `ApiException` (e.g. 503), there is no sale box.
- `buyer/product.html` shows:
  - a sale box: "⚡ Flash sale", the sale price, the regular price in `<s>`, and `Còn khoảng r/q suất · ` followed by a span with `data-countdown-to` and `data-countdown-prefix`;
  - a "Mua ngay" form (`POST /flash-sales/{id}/buy?productId=`) only when the sale is OPEN and the user has `hasRole('BUYER')`;
  - an `alert` fragment for the flash attribute `alert`.

"Mua ngay":
- `FlashSalePageController`:
  - On success it redirects to `/orders/{id}`.
  - On a 409 whose `code` is SOLD_OUT, SALE_NOT_OPEN or ALREADY_USED, or on a 429, it redirects to `/products/{productId}` with the flash attribute `alert`. The messages are the exact strings from the brief.
  - Any other error is rethrown to `ApiErrorAdvice`.
- `WebSecurityConfig`: `/flash-sales/**` now requires the BUYER role.

Seller form:
- `SellerFlashSaleController` serves GET and POST `/seller/products/{id}/flash-sales`.
- It checks that the product belongs to one of the seller's shops with `SellerProductController.myShop`; otherwise it returns 404.
- `datetime-local` values go through `LocalDateTime.parse(...).atZone(zone).toInstant()`. The zone comes from `marketplace.web.zone`, default `Asia/Ho_Chi_Minh`; `application.yml` reads it from `MARKETPLACE_WEB_ZONE`.
- A test confirms that `2026-12-20T20:00` is sent as `2026-12-20T13:00:00Z`.
- Input that cannot be parsed, and API 400/409/422 responses, show in `form-error` with the values the seller typed. Success redirects to `/seller/shops/{shopId}/products`.
- `seller/products.html` has a "Tạo flash sale" link on each row.

Other pages:
- `buyer/order.html` shows `<mark>Flash sale</mark>` before the status badge when `flashSaleId` is set. It sits outside the polled or swapped fragments.
- `layout.html`: `tick()` now also updates `[data-countdown-to]`, writing `prefix + mm:ss`. At zero it reloads the page once; a `sessionStorage` mark keyed by the target instant stops a reload loop when the browser's clock runs ahead of the server's.

## Needs a manual browser check (not done; I cannot run a browser)

- Countdown: the text updates every second; at zero the page reloads exactly once, and a SCHEDULED sale then shows as OPEN with the button.
- `mm:ss` follows the brief literally, so minutes are not capped at 59. A sale that starts days from now shows e.g. "bắt đầu sau 2880:00". Consider an hours or days format.
- How the sale box, the `<mark>` label and the redirected alert look with Pico CSS.
- The "Mua ngay" form posts with the hidden CSRF field. Thymeleaf adds it through `th:action`, as on the existing seller forms, but tests send `csrf()` themselves, so this is not proven by a test.
- On a live stack:
  - the gateway's 429 body shape. An empty or non-JSON body still becomes an `ApiException` with status 429, so the message is the same.
  - the `datetime-local` value format in real browsers. Chrome can send seconds (`2026-12-20T20:00:30`) when `step` is set; `LocalDateTime.parse` accepts that.

## Other notes

- `ProductPageController` treats every `ApiException` from `listFlashSales` as "no sale", 401 and 429 included, as the brief says.
- The 429 message lives in `ApiException.TOO_FAST`, so the advice and the controller share it without making `ApiErrorAdvice` public.
- The orders list (`buyer/orders.html`) gets no label. The brief only asks for one on the order page.
