package com.marketplace.web;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** JSON bodies shaped like the marketplace API's responses. */
public final class ApiJson {

    private ApiJson() {
    }

    public static String pageJson(String... items) {
        return pageJson(0, 1, items);
    }

    public static String pageJson(int page, int totalPages, String... items) {
        return """
                {"content":[%s],"page":%d,"size":20,"totalElements":%d,"totalPages":%d}"""
                .formatted(String.join(",", items), page, items.length, totalPages);
    }

    public static String shopJson(UUID id, String name) {
        return """
                {"id":"%s","name":"%s","slug":"%s","ownerId":"s1","createdAt":"2026-12-01T10:00:00Z","updatedAt":"2026-12-01T10:00:00Z"}"""
                .formatted(id, name, name.toLowerCase().replace(' ', '-'));
    }

    public static String productJson(UUID id, UUID shopId, String name, String price) {
        return """
                {"id":"%s","shopId":"%s","name":"%s","description":"Mô tả %s","price":%s,"createdAt":"2026-12-01T10:00:00Z","updatedAt":"2026-12-01T10:00:00Z"}"""
                .formatted(id, shopId, name, name, price);
    }

    /** An order of "Shop A", as the order list returns it. */
    public static String orderSummaryJson(UUID id, UUID shopId, String status, String cancelReason, String total) {
        return """
                {"id":"%s","checkoutId":"%s","shopId":"%s","shopName":"Shop A","status":"%s","cancelReason":%s,"total":%s,"createdAt":"2026-12-02T09:30:00Z"}"""
                .formatted(id, UUID.randomUUID(), shopId, status, quoted(cancelReason), total);
    }

    /** An order with one line: 2 × "Ấm trà" at half the total, from "Shop A", with no deadline or failure. */
    public static String orderDetailJson(UUID id, UUID shopId, String status, String cancelReason, String total) {
        return orderDetailJson(id, shopId, status, cancelReason, total, null, null);
    }

    /** Same, with the payment deadline (an ISO-8601 instant) and the last payment failure code. */
    public static String orderDetailJson(UUID id, UUID shopId, String status, String cancelReason, String total,
            String paymentDeadline, String paymentFailure) {
        return orderDetailJson(id, shopId, status, cancelReason, total, paymentDeadline, paymentFailure, null);
    }

    /** Same, with the tracking code the API sends once the order has shipped (null before that). */
    public static String orderDetailJson(UUID id, UUID shopId, String status, String cancelReason, String total,
            String paymentDeadline, String paymentFailure, String trackingCode) {
        var half = new java.math.BigDecimal(total).divide(java.math.BigDecimal.TWO);
        return """
                {"id":"%s","checkoutId":"%s","shopId":"%s","shopName":"Shop A","status":"%s","cancelReason":%s,"total":%s,
                 "paymentDeadline":%s,"paymentFailure":%s,"trackingCode":%s,
                 "createdAt":"2026-12-02T09:30:00Z","updatedAt":"2026-12-02T09:30:01Z",
                 "lines":[{"productId":"%s","productName":"Ấm trà","unitPrice":%s,"quantity":2,"lineTotal":%s}]}"""
                .formatted(id, UUID.randomUUID(), shopId, status, quoted(cancelReason), total,
                        quoted(paymentDeadline), quoted(paymentFailure), quoted(trackingCode), UUID.randomUUID(), half, total);
    }

    /** The order JSON with the buyer-only {@code timeline}; each entry is built with {@link #timelineEntryJson}. */
    public static String withTimeline(String orderJson, String... entries) {
        return orderJson.replaceFirst("\\{", "{\"timeline\":[" + String.join(",", entries) + "],");
    }

    public static String timelineEntryJson(String type, String status, String cancelReason, String paymentFailure,
            String trackingCode, String at) {
        return """
                {"type":"%s","status":"%s","cancelReason":%s,"paymentFailure":%s,"trackingCode":%s,"at":"%s"}"""
                .formatted(type, status, quoted(cancelReason), quoted(paymentFailure), quoted(trackingCode), at);
    }

    /** The same order JSON, placed from a flash sale (the API sends {@code flashSaleId}, null for cart orders). */
    public static String fromFlashSale(String orderJson, UUID saleId) {
        return orderJson.replaceFirst("\\{", "{\"flashSaleId\":\"" + saleId + "\",");
    }

    /** A flash sale as {@code GET /api/inventory/flash-sales} lists it; times are ISO-8601 instants. */
    public static String flashSaleJson(UUID id, UUID productId, UUID shopId, String price, int quota, int remaining,
            String startsAt, String endsAt, String status) {
        return """
                {"id":"%s","productId":"%s","shopId":"%s","price":%s,"quota":%d,"remaining":%d,"startsAt":"%s","endsAt":"%s","status":"%s"}"""
                .formatted(id, productId, shopId, price, quota, remaining, startsAt, endsAt, status);
    }

    /** A 409 refusal with the machine-readable {@code code} property (SOLD_OUT, SALE_NOT_OPEN, ALREADY_USED). */
    public static String problemJson(int status, String detail, String code) {
        return """
                {"type":"about:blank","title":"Conflict","status":%d,"detail":"%s","code":"%s"}"""
                .formatted(status, detail, code);
    }

    /** A shop summary: {@code days} are {@code date, total, paidOrders} triples, {@code topProducts} entries from {@link #topProductJson}. */
    public static String summaryJson(String from, String to, String total, long paidOrders, String days,
            String... topProducts) {
        return """
                {"from":"%s","to":"%s",
                 "statusCounts":{"PENDING":0,"RESERVED":3,"PAYING":0,"PAID":5,"SELLER_CONFIRMED":0,"SHIPPING":2,"DELIVERED":7,"CANCELLED":1},
                 "revenue":{"total":%s,"paidOrders":%d,"byDay":[%s]},
                 "topProducts":[%s]}"""
                .formatted(from, to, total, paidOrders, days, String.join(",", topProducts));
    }

    public static String dayJson(String date, String total, long paidOrders) {
        return "{\"date\":\"%s\",\"total\":%s,\"paidOrders\":%d}".formatted(date, total, paidOrders);
    }

    public static String topProductJson(String name, long quantity, String revenue) {
        return """
                {"productId":"%s","productName":"%s","quantity":%d,"revenue":%s}"""
                .formatted(UUID.randomUUID(), name, quantity, revenue);
    }

    private static String quoted(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    public static String problemJson(int status, String detail) {
        return """
                {"type":"about:blank","title":"Error","status":%d,"detail":"%s"}""".formatted(status, detail);
    }

    /** A 400 with field errors, as the API reports failed validation; arguments are field, message pairs. */
    public static String validationProblemJson(String... fieldAndMessage) {
        List<String> errors = new ArrayList<>();
        for (int i = 0; i + 1 < fieldAndMessage.length; i += 2) {
            errors.add("{\"field\":\"%s\",\"message\":\"%s\"}".formatted(fieldAndMessage[i], fieldAndMessage[i + 1]));
        }
        return """
                {"type":"about:blank","title":"Bad Request","status":400,"detail":"Invalid request content.","errors":[%s]}"""
                .formatted(String.join(",", errors));
    }
}
