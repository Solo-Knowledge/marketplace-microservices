package com.marketplace.web.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * This app's own copies of the API's JSON shapes, holding only what the pages show. Order
 * statuses and cancel reasons stay strings, so a value added to the API later still renders.
 */
public final class ApiDtos {

    private ApiDtos() {
    }

    public record Page<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

        public boolean hasPrevious() {
            return page > 0;
        }

        public boolean hasNext() {
            return page + 1 < totalPages;
        }
    }

    public record Shop(UUID id, String name, String slug, String ownerId) {
    }

    public record Product(UUID id, UUID shopId, String name, @Nullable String description, BigDecimal price) {
    }

    public record Stock(UUID productId, UUID shopId, int available) {
    }

    public record CartItem(UUID productId, @Nullable UUID shopId, @Nullable String name,
            @Nullable BigDecimal unitPrice, int quantity, @Nullable BigDecimal lineTotal, boolean available) {
    }

    public record Cart(long version, List<CartItem> items, @Nullable BigDecimal total, boolean detailsUnavailable) {

        public int quantityOf(UUID productId) {
            return items.stream().filter(item -> item.productId().equals(productId))
                    .mapToInt(CartItem::quantity).findFirst().orElse(0);
        }
    }

    public record CheckoutOrder(UUID orderId, UUID shopId, String status, @Nullable String cancelReason,
            BigDecimal total) {

        /** The checkout answer carries no payment or shipping details; these keep the shared status badge uniform. */
        public @Nullable String paymentDeadline() {
            return null;
        }

        public @Nullable String paymentFailure() {
            return null;
        }

        public @Nullable String trackingCode() {
            return null;
        }

        /** Same name as on the other order shapes, so the status badge fragment can show it. */
        public UUID id() {
            return orderId;
        }
    }

    public record CheckoutResult(UUID checkoutId, List<CheckoutOrder> orders) {
    }

    /** {@code shopName} comes with the order, so the list does not need the catalog service. */
    public record OrderSummary(UUID id, UUID checkoutId, @Nullable UUID flashSaleId, UUID shopId, @Nullable String shopName, String status,
            @Nullable String cancelReason, BigDecimal total, Instant createdAt) {
    }

    public record OrderLine(UUID productId, String productName, BigDecimal unitPrice, int quantity,
            BigDecimal lineTotal) {
    }

    /** One step of an order's history; {@code type} is the event name, kept a string like the statuses. */
    public record TimelineEntry(String type, String status, @Nullable String cancelReason,
            @Nullable String paymentFailure, @Nullable String trackingCode, Instant at) {
    }

    /**
     * {@code timeline} is only in the single-order read, null elsewhere. {@code paymentDeadline} stays the ISO-8601 instant text the API sent (e.g. {@code 2026-12-09T08:15:00Z});
     * the browser counts down to it, so it is never reformatted here. {@code flashSaleId} is set on orders
 * placed with "Mua ngay" from a flash sale, null on orders from the cart.
     */
    public record OrderDetail(UUID id, UUID checkoutId, @Nullable UUID flashSaleId, UUID shopId, @Nullable String shopName, String status,
            @Nullable String cancelReason, BigDecimal total, @Nullable String paymentDeadline,
            @Nullable String paymentFailure, @Nullable String trackingCode, Instant createdAt, Instant updatedAt,
            List<OrderLine> lines, @Nullable List<TimelineEntry> timeline) {
    }

    /** {@code statusCounts} covers every order of the shop; revenue and topProducts only the range. */
    public record ShopSummary(LocalDate from, LocalDate to, Map<String, Long> statusCounts, Revenue revenue,
            List<TopProduct> topProducts) {
    }

    public record Revenue(BigDecimal total, long paidOrders, List<Day> byDay) {
    }

    public record Day(LocalDate date, BigDecimal total, long paidOrders) {
    }

    public record TopProduct(UUID productId, String productName, long quantity, BigDecimal revenue) {
    }

    /**
     * A flash sale of one product. {@code remaining} is the API's estimate; {@code status} is
     * {@code SCHEDULED}, {@code OPEN} or {@code ENDED}, kept a string like the order statuses.
     */
    public record FlashSale(UUID id, UUID productId, UUID shopId, BigDecimal price, int quota, int remaining,
            Instant startsAt, Instant endsAt, String status) {

        public boolean isOpen() {
            return "OPEN".equals(status);
        }

        public boolean isScheduled() {
            return "SCHEDULED".equals(status);
        }
    }

    public record CreateFlashSale(UUID productId, BigDecimal price, int quota, Instant startsAt, Instant endsAt) {
    }

    public record CreateShop(String name, String slug) {
    }

    public record RenameShop(String name) {
    }

    public record CreateProduct(UUID shopId, String name, @Nullable String description, BigDecimal price) {
    }

    public record UpdateProduct(String name, @Nullable String description, BigDecimal price) {
    }

    public record SetStock(int available) {
    }

    public record SetQuantity(int quantity) {
    }
}
