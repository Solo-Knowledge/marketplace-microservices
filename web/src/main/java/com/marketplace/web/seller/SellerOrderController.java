package com.marketplace.web.seller;

import com.marketplace.web.PageLinks;
import com.marketplace.web.api.ApiDtos.OrderDetail;
import com.marketplace.web.api.ApiDtos.Page;
import com.marketplace.web.api.ApiDtos.Shop;
import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.MarketplaceApi;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    static final List<String> FILTERS = List.of("", "RESERVED", "PAYING", "PAID", "SELLER_CONFIRMED", "SHIPPING",
            "DELIVERED", "CANCELLED");

    private static final Logger log = LoggerFactory.getLogger(SellerOrderController.class);

    static final String CATALOG_DOWN = "Không tải được thông tin shop lúc này; danh sách đơn vẫn đầy đủ.";

    private final MarketplaceApi api;

    SellerOrderController(MarketplaceApi api) {
        this.api = api;
    }

    /**
     * The shop comes from the catalog (the monolith), the orders from order-service. If the catalog is down
     * the page still lists the orders: order-service only returns the caller's own, so nothing leaks, and
     * the heading falls back to the shop name on the orders, or the shop id.
     */
    @GetMapping("/seller/shops/{shopId}/orders")
    String orders(@PathVariable UUID shopId, @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "0") int page, Model model) {
        Shop shop = null;
        try {
            shop = SellerProductController.myShop(api, shopId);
        } catch (ApiException ex) {
            if (ex.status() < 500) {
                throw ex;
            }
            log.warn("Catalog unavailable ({}); listing the orders of shop {} without it", ex.status(), shopId);
        }
        Page<OrderDetail> orders = api.listShopOrders(shopId, status.isBlank() ? null : status,
                Math.max(page, 0), SellerShopController.PAGE_SIZE);
        if (shop == null) {
            String name = orders.content().stream().map(OrderDetail::shopName).filter(Objects::nonNull)
                    .findFirst().orElse(shopId.toString());
            shop = new Shop(shopId, name, "", "");
            model.addAttribute("catalogDown", CATALOG_DOWN);
        }
        model.addAttribute("shop", shop);
        model.addAttribute("status", status);
        model.addAttribute("filters", FILTERS);
        model.addAttribute("orders", orders);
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
