package com.marketplace.notification;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Builds the emails for an order event: plain Vietnamese text, no I/O. */
final class Emails {

    enum Recipient { BUYER, SELLER }

    record Draft(Recipient who, String subject, String body) {
    }

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    // Same labels as the web.
    private static final Map<String, String> CANCEL_REASONS = Map.of(
            "OUT_OF_STOCK", "Hết hàng",
            "PAYMENT_EXPIRED", "Quá hạn thanh toán",
            "BUYER_CANCELLED", "Bạn đã huỷ đơn");

    private static final Map<String, String> PAYMENT_FAILURES = Map.of(
            "INSUFFICIENT_FUNDS", "ví không đủ tiền");

    private Emails() {
    }

    /** @return the emails to send for an event of this type; empty for the types that send none */
    static List<Draft> forEvent(String type, OrderEvent event) {
        String shortId = event.orderId().toString().substring(0, 8);
        return switch (type) {
            case "OrderReserved" -> List.of(buyer("Đơn " + shortId + " đang chờ thanh toán", event,
                    "Shop: " + event.shopName(),
                    "Tổng tiền: " + money(event.total()),
                    "Hạn thanh toán: " + time(event.paymentDeadline())));
            case "OrderPaymentFailed" -> List.of(buyer("Thanh toán đơn " + shortId + " chưa thành công", event,
                    "Lý do: " + PAYMENT_FAILURES.getOrDefault(event.paymentFailure(), String.valueOf(event.paymentFailure())),
                    "Bạn có thể thử thanh toán lại trước " + time(event.paymentDeadline()) + "."));
            case "OrderPaid" -> List.of(
                    buyer("Đơn " + shortId + " đã được thanh toán", event,
                            "Shop: " + event.shopName(),
                            "Tổng tiền: " + money(event.total())),
                    new Draft(Recipient.SELLER, "Shop " + event.shopName() + " có đơn mới đã thanh toán",
                            body(event, "Các mặt hàng cần chuẩn bị:" + event.lines().stream()
                                    .map(line -> "\n- " + line.productName() + " × " + line.quantity())
                                    .collect(Collectors.joining()))));
            case "OrderCancelled" -> List.of(buyer("Đơn " + shortId + " đã bị huỷ", event,
                    "Lý do: " + CANCEL_REASONS.getOrDefault(event.cancelReason(), String.valueOf(event.cancelReason()))));
            case "OrderShipped" -> List.of(buyer("Đơn " + shortId + " đang được giao", event,
                    "Mã vận đơn: " + event.trackingCode()));
            case "OrderDelivered" -> List.of(buyer("Đơn " + shortId + " đã giao thành công", event,
                    "Shop: " + event.shopName()));
            default -> List.of();
        };
    }

    /** Types that send an email; the listener skips every other type without reading it. */
    static boolean sendsFor(String type) {
        return switch (type) {
            case "OrderReserved", "OrderPaymentFailed", "OrderPaid", "OrderCancelled", "OrderShipped",
                 "OrderDelivered" -> true;
            default -> false;
        };
    }

    private static Draft buyer(String subject, OrderEvent event, String... lines) {
        return new Draft(Recipient.BUYER, subject, body(event, String.join("\n", lines)));
    }

    /** The last line always carries the full order id, so scripts can find the email. */
    private static String body(OrderEvent event, String content) {
        return content + "\n\nMã đơn: " + event.orderId();
    }

    private static String money(BigDecimal amount) {
        return new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)).format(amount);
    }

    private static String time(@Nullable Instant instant) {
        return instant == null ? "-" : TIME.format(instant);
    }
}
