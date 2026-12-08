package com.marketplace.web.seller;

import com.marketplace.web.PageLinks;
import com.marketplace.web.api.ApiDtos.CreateShop;
import com.marketplace.web.api.ApiDtos.RenameShop;
import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.MarketplaceApi;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/** The seller's own shops. Ownership is checked by the API on every change. */
@Controller
class SellerShopController {

    static final int PAGE_SIZE = 20;

    private final MarketplaceApi api;

    SellerShopController(MarketplaceApi api) {
        this.api = api;
    }

    @GetMapping("/seller/shops")
    String shops(@RequestParam(defaultValue = "0") int page, Model model) {
        return page(Math.max(page, 0), "", "", model);
    }

    @PostMapping("/seller/shops")
    String create(@RequestParam String name, @RequestParam String slug, Model model) {
        try {
            api.createShop(new CreateShop(name, slug));
            return "redirect:/seller/shops";
        } catch (ApiException ex) {
            if (!ex.isRejectedInput()) {
                throw ex;
            }
            model.addAttribute("formError", ex);
            return page(0, name, slug, model);
        }
    }

    @PostMapping("/seller/shops/{id}/name")
    String rename(@PathVariable UUID id, @RequestParam String name, Model model) {
        model.addAttribute("shop", api.renameShop(id, new RenameShop(name)));
        return "seller/shops :: shop-row";
    }

    /** Empty body: HTMX swaps the row out. */
    @DeleteMapping("/seller/shops/{id}")
    @ResponseBody
    String delete(@PathVariable UUID id) {
        api.deleteShop(id);
        return "";
    }

    private String page(int page, String name, String slug, Model model) {
        model.addAttribute("shops", api.listMyShops(page, PAGE_SIZE));
        model.addAttribute("name", name);
        model.addAttribute("slug", slug);
        model.addAttribute("pageLink", PageLinks.prefix("/seller/shops", Map.of()));
        return "seller/shops";
    }
}
