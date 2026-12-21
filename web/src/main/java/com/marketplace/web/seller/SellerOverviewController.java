package com.marketplace.web.seller;

import com.marketplace.web.api.ApiDtos.Day;
import com.marketplace.web.api.ApiDtos.Shop;
import com.marketplace.web.api.ApiDtos.ShopSummary;
import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.MarketplaceApi;
import com.marketplace.web.api.OrderLabels;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/** A shop's current orders by status, revenue by day and best sellers, read from order-query-service. */
@Controller
class SellerOverviewController {

    private static final Logger log = LoggerFactory.getLogger(SellerOverviewController.class);

    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter LONG_DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** One status with its count, linking to the order list filtered on it. */
    record StatusCount(String status, String label, long count) {
    }

    /** One day with payments: {@code total} is the bar's value, {@code label} the date as shown. */
    record DayRow(String label, BigDecimal total, long paidOrders) {
    }

    private final MarketplaceApi api;
    private final OrderLabels labels;

    SellerOverviewController(MarketplaceApi api, OrderLabels labels) {
        this.api = api;
        this.labels = labels;
    }

    /** Like the order list, the page does not depend on the catalog being up: the heading falls back to the shop id. */
    @GetMapping("/seller/shops/{shopId}/overview")
    String overview(@PathVariable UUID shopId, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to, Model model) {
        Shop shop;
        try {
            shop = SellerProductController.myShop(api, shopId);
        } catch (ApiException ex) {
            if (ex.status() < 500) {
                throw ex;
            }
            log.warn("Catalog unavailable ({}); showing the overview of shop {} without it", ex.status(), shopId);
            shop = new Shop(shopId, shopId.toString(), "", "");
            model.addAttribute("catalogDown", SellerOrderController.CATALOG_DOWN);
        }
        model.addAttribute("shop", shop);
        // Kept as typed: the API validates the dates and the page shows its reason.
        Map<String, String> typed = new LinkedHashMap<>();
        typed.put("from", from);
        typed.put("to", to);
        model.addAttribute("typed", typed);
        try {
            ShopSummary summary = api.getShopSummary(shopId, blankToNull(from), blankToNull(to));
            if (from.isBlank() && to.isBlank()) {
                typed.put("from", summary.from().toString());
                typed.put("to", summary.to().toString());
            }
            fill(summary, model);
        } catch (ApiException ex) {
            if (!ex.isRejectedInput()) {
                throw ex;
            }
            model.addAttribute("formError", ex);
        }
        return "seller/overview";
    }

    private void fill(ShopSummary summary, Model model) {
        // Pending orders (PENDING, "Đang giữ hàng") and orders of any status the API adds later are not offered: the order list filters on FILTERS only.
        List<StatusCount> statuses = SellerOrderController.FILTERS.stream().filter(status -> !status.isEmpty())
                .map(status -> new StatusCount(status, "PAID".equals(status) ? "Cần chuẩn bị" : labels.status(status),
                        summary.statusCounts().getOrDefault(status, 0L)))
                .toList();
        DateTimeFormatter dayFormat = summary.from().getYear() == summary.to().getYear() ? SHORT_DAY : LONG_DAY;
        List<Day> paidDays = summary.revenue().byDay().stream().filter(day -> day.paidOrders() > 0).toList();
        BigDecimal highest = paidDays.stream().map(Day::total).max(BigDecimal::compareTo).orElse(BigDecimal.ONE);
        model.addAttribute("summary", summary);
        model.addAttribute("statuses", statuses);
        model.addAttribute("days", paidDays.stream()
                .map(day -> new DayRow(dayFormat.format(day.date()), day.total(), day.paidOrders())).toList());
        model.addAttribute("daysHidden", paidDays.size() < summary.revenue().byDay().size());
        model.addAttribute("highest", highest.signum() > 0 ? highest : BigDecimal.ONE);
    }

    private static String blankToNull(String value) {
        return value.isBlank() ? null : value;
    }
}
