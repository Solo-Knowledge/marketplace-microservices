package com.marketplace.web.seller;

import com.marketplace.web.PageLinks;
import com.marketplace.web.api.MarketplaceApi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Orders placed at one of the seller's shops, and confirming that a paid order is packed. */
@Controller
class SellerOrderController {

    /** Statuses a seller can filter on; "" means all. */
    static final List<String> FILTERS = List.of("", "RESERVED", "PAYING", "PAID", "SELLER_CONFIRMED", "CANCELLED");

    private final MarketplaceApi api;

    SellerOrderController(MarketplaceApi api) {
        this.api = api;
    }

    @GetMapping("/seller/shops/{shopId}/orders")
    String orders(@PathVariable UUID shopId, @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "0") int page, Model model) {
        var shop = SellerProductController.myShop(api, shopId);
        model.addAttribute("shop", shop);
        model.addAttribute("status", status);
        model.addAttribute("filters", FILTERS);
        model.addAttribute("orders", api.listShopOrders(shopId, status.isBlank() ? null : status,
                Math.max(page, 0), SellerShopController.PAGE_SIZE));
        model.addAttribute("pageLink",
                PageLinks.prefix("/seller/shops/" + shopId + "/orders", Map.of("status", status)));
        return "seller/orders";
    }

    @PostMapping("/seller/orders/{id}/confirm")
    String confirm(@PathVariable UUID id, Model model) {
        model.addAttribute("order", api.confirmOrder(id));
        return "seller/orders :: order-row";
    }
}
