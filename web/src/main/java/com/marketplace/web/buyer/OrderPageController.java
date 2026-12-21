package com.marketplace.web.buyer;

import com.marketplace.web.PageLinks;
import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.ApiDtos.OrderDetail;
import com.marketplace.web.api.MarketplaceApi;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The buyer's orders. The API only returns the caller's own orders (404 for anyone else's). Nothing here
 * calls the catalog: orders carry their shop name, so these pages keep working while the catalog service is down.
 */
@Controller
class OrderPageController {

    /** A just-placed order is awaited for tries 1 to 9; the tenth miss is a real 404. */
    private static final int MAX_PLACED_TRIES = 10;

    private final MarketplaceApi api;

    OrderPageController(MarketplaceApi api) {
        this.api = api;
    }

    @GetMapping("/orders")
    String orders(@RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("orders", api.listMyOrders(Math.max(page, 0), ProductPageController.PAGE_SIZE));
        model.addAttribute("pageLink", PageLinks.prefix("/orders", Map.of()));
        return "buyer/orders";
    }

    @GetMapping("/orders/{id}")
    String order(@PathVariable UUID id, @RequestParam(required = false) @Nullable Integer placed, Model model,
            HttpServletResponse response) {
        try {
            model.addAttribute("order", api.getOrder(id));
            return "buyer/order";
        } catch (ApiException e) {
            // Orders are read from an eventually consistent read model: one just placed may not be there yet.
            // Only a 404 for an order we just placed is worth waiting for; any other failure is real.
            if (e.status() != 404 || placed == null || placed < 1 || placed >= MAX_PLACED_TRIES) {
                throw e;
            }
            response.setHeader("Refresh", "1; url=/orders/" + id + "?placed=" + (placed + 1));
            return "buyer/order-pending";
        }
    }

    /** The status badge alone, polled by the order page while the order is still in progress. */
    @GetMapping("/orders/{id}/status")
    String status(@PathVariable UUID id, @RequestParam(required = false) String seen, Model model,
            HttpServletResponse response) {
        OrderDetail order;
        try {
            order = api.getOrder(id);
        } catch (ApiException e) {
            if (e.status() != 404) {
                throw e;
            }
            // Not in the read model yet: HTMX leaves the page alone on 204 and the badge polls again.
            response.setStatus(HttpStatus.NO_CONTENT.value());
            return "fragments/alert :: empty";
        }
        model.addAttribute("order", order);
        // The buttons are only re-sent when what the page shows (status, last failure) has moved on.
        String now = order.status() + ":" + (order.paymentFailure() == null ? "" : order.paymentFailure());
        // The timeline grows with every status change, so it follows the same rule.
        model.addAttribute("changed", !now.equals(seen));
        return "buyer/order :: status-update";
    }

    /** Starts a payment attempt; the API answers 202 and the status polling picks up the outcome. */
    @PostMapping("/orders/{id}/pay")
    String pay(@PathVariable UUID id, Model model) {
        model.addAttribute("order", api.pay(id));
        return "buyer/order :: status-badge";
    }

    @PostMapping("/orders/{id}/cancel")
    String cancel(@PathVariable UUID id, Model model) {
        model.addAttribute("order", api.cancel(id));
        return "buyer/order :: status-badge";
    }
}
