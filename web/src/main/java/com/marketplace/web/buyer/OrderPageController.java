package com.marketplace.web.buyer;

import com.marketplace.web.PageLinks;
import com.marketplace.web.api.ApiDtos.OrderDetail;
import com.marketplace.web.api.MarketplaceApi;
import java.util.Map;
import java.util.UUID;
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
    String order(@PathVariable UUID id, Model model) {
        model.addAttribute("order", api.getOrder(id));
        return "buyer/order";
    }

    /** The status badge alone, polled by the order page while the order is still in progress. */
    @GetMapping("/orders/{id}/status")
    String status(@PathVariable UUID id, @RequestParam(required = false) String seen, Model model) {
        OrderDetail order = api.getOrder(id);
        model.addAttribute("order", order);
        // The buttons are only re-sent when what the page shows (status, last failure) has moved on.
        String now = order.status() + ":" + (order.paymentFailure() == null ? "" : order.paymentFailure());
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
