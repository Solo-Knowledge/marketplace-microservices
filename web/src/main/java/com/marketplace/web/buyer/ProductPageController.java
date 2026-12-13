package com.marketplace.web.buyer;

import com.marketplace.web.PageLinks;
import com.marketplace.web.api.ApiDtos.FlashSale;
import com.marketplace.web.api.ApiDtos.Product;
import com.marketplace.web.api.ApiDtos.Shop;
import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.MarketplaceApi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
class ProductPageController {

    static final int PAGE_SIZE = 20;
    /** Shops listed for the filter and for showing shop names; enough for a demo. */
    static final int SHOP_LIMIT = 100;

    private final MarketplaceApi api;

    ProductPageController(MarketplaceApi api) {
        this.api = api;
    }

    @GetMapping("/products")
    String products(@RequestParam(required = false) @Nullable UUID shopId,
            @RequestParam(defaultValue = "0") int page, Model model) {
        var shops = api.listShops(0, SHOP_LIMIT).content();
        model.addAttribute("shops", shops);
        model.addAttribute("shopNames", byId(shops));
        model.addAttribute("shopId", shopId);
        model.addAttribute("products", api.listProducts(shopId, Math.max(page, 0), PAGE_SIZE));
        model.addAttribute("pageLink", PageLinks.prefix("/products", Map.of("shopId", shopId == null ? "" : shopId)));
        return "buyer/products";
    }

    @GetMapping("/products/{id}")
    String product(@PathVariable UUID id, Model model) {
        Product product = api.getProduct(id);
        model.addAttribute("product", product);
        model.addAttribute("shopName", shopNames(api).getOrDefault(product.shopId(), product.shopId().toString()));
        model.addAttribute("flashSale", flashSale(id));
        return "buyer/product";
    }

    /**
     * The product's next or running sale, if any. The sale box is an extra: when inventory cannot
     * answer, the page still shows the product, without the box.
     */
    private @Nullable FlashSale flashSale(UUID productId) {
        try {
            List<FlashSale> sales = api.listFlashSales(productId);
            return sales.isEmpty() ? null : sales.getFirst();
        } catch (ApiException ex) {
            return null;
        }
    }

    /** Shop id to shop name, from the first {@value #SHOP_LIMIT} shops. */
    static Map<UUID, String> shopNames(MarketplaceApi api) {
        return byId(api.listShops(0, SHOP_LIMIT).content());
    }

    private static Map<UUID, String> byId(List<Shop> shops) {
        return shops.stream().collect(Collectors.toMap(Shop::id, Shop::name, (a, b) -> a));
    }
}
