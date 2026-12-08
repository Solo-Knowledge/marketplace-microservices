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
            "PENDING", "Đang xử lý",
            "RESERVED", "Đã giữ hàng",
            "PAID", "Đã thanh toán",
            "SELLER_CONFIRMED", "Đã chuẩn bị hàng",
            "CANCELLED", "Đã huỷ");

    private static final Map<String, String> CANCEL_REASONS = Map.of(
            "OUT_OF_STOCK", "Hết hàng",
            "PAYMENT_DECLINED", "Thanh toán bị từ chối",
            "CONTENTION", "Nhiều người cùng mua, vui lòng thử lại",
            "INVENTORY_UNAVAILABLE", "Kho hàng tạm thời không phản hồi, vui lòng thử lại",
            "PAYMENT_UNAVAILABLE", "Thanh toán tạm thời không phản hồi");

    public String status(String status) {
        return STATUSES.getOrDefault(status, status);
    }

    public @Nullable String cancelReason(@Nullable String reason) {
        return reason == null ? null : CANCEL_REASONS.getOrDefault(reason, reason);
    }

    /** A timestamp in Vietnam time, e.g. {@code 02/12/2026 16:30}. */
    public String time(Instant instant) {
        return TIME.format(instant);
    }

    /** Statuses that will still change on their own; pages poll while an order is in one. */
    public boolean inProgress(String status) {
        return "PENDING".equals(status) || "RESERVED".equals(status);
    }
}
