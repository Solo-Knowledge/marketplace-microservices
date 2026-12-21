package com.marketplace.web.api;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Vietnamese labels for order statuses and cancel reasons. A value this app does not know yet is
 * shown as it is. Templates call it as {@code ${@labels.status(order.status)}}.
 */
@Component("labels")
public class OrderLabels {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    private static final Map<String, String> STATUSES = Map.of(
            "PENDING", "Đang giữ hàng",
            "RESERVED", "Chờ thanh toán",
            "PAYING", "Đang thanh toán",
            "PAID", "Đã thanh toán",
            "SELLER_CONFIRMED", "Đã chuẩn bị hàng",
            "SHIPPING", "Đang giao",
            "DELIVERED", "Đã giao",
            "CANCELLED", "Đã huỷ");

    private static final Map<String, String> CANCEL_REASONS = Map.of(
            "OUT_OF_STOCK", "Hết hàng",
            "PAYMENT_EXPIRED", "Quá hạn thanh toán",
            "BUYER_CANCELLED", "Bạn đã huỷ đơn");

    private static final Map<String, String> PAYMENT_FAILURES = Map.of(
            "INSUFFICIENT_FUNDS", "ví không đủ tiền");

    /** Why the last payment attempt failed, as shown after "Lần thanh toán trước không thành công: ". */
    public @Nullable String paymentFailure(@Nullable String code) {
        return code == null ? null : PAYMENT_FAILURES.getOrDefault(code, code);
    }

    public String status(String status) {
        return STATUSES.getOrDefault(status, status);
    }

    public @Nullable String cancelReason(@Nullable String reason) {
        return reason == null ? null : CANCEL_REASONS.getOrDefault(reason, reason);
    }

    /** One line of the order's history, or null for an event the next line already says. */
    public @Nullable String event(ApiDtos.TimelineEntry entry) {
        return switch (entry.type()) {
            case "OrderPlaced" -> "Đã đặt hàng";
            case "OrderReserved" -> "Đã giữ hàng";
            case "OrderPaymentStarted" -> null;
            case "OrderPaymentFailed" -> entry.paymentFailure() == null ? "Thanh toán không thành công"
                    : "Thanh toán không thành công: " + paymentFailure(entry.paymentFailure());
            case "OrderPaid" -> "Đã thanh toán";
            case "OrderSellerConfirmed" -> "Người bán đã chuẩn bị hàng";
            case "OrderShipped" -> entry.trackingCode() == null ? "Đang giao"
                    : "Đang giao · Mã vận đơn: " + entry.trackingCode();
            case "OrderDelivered" -> "Đã giao";
            case "OrderCancelled" -> entry.cancelReason() == null ? "Đã huỷ"
                    : "Đã huỷ · " + cancelReason(entry.cancelReason());
            default -> entry.status();
        };
    }

    /** A timestamp in Vietnam time, e.g. {@code 02/12/2026 16:30}. */
    public String time(Instant instant) {
        return TIME.format(instant);
    }

    /** Statuses that will still change on their own; pages poll while an order is in one. */
    public boolean inProgress(String status) {
        return switch (status) {
            case "PENDING", "RESERVED", "PAYING", "SELLER_CONFIRMED", "SHIPPING" -> true;
            default -> false;
        };
    }
}
