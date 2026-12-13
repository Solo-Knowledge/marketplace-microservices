package com.marketplace.web.seller;

import com.marketplace.web.api.ApiDtos.CreateFlashSale;
import com.marketplace.web.api.ApiDtos.Product;
import com.marketplace.web.api.ApiDtos.Shop;
import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.MarketplaceApi;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * A seller starts a flash sale of one of their products. The form's {@code datetime-local} fields
 * have no zone: they are read as the shop's local time ({@code marketplace.web.zone}, Vietnam by
 * default) and sent to the API as instants.
 */
@Controller
class SellerFlashSaleController {

    private final MarketplaceApi api;
    private final ZoneId zone;

    SellerFlashSaleController(MarketplaceApi api, @Value("${marketplace.web.zone:Asia/Ho_Chi_Minh}") String zone) {
        this.api = api;
        this.zone = ZoneId.of(zone);
    }

    /** What the seller typed, shown again when it is rejected. Times as the form sends them: 2026-12-20T20:00. */
    record SaleForm(String price, String quota, String startsAt, String endsAt) {
    }

    @GetMapping("/seller/products/{id}/flash-sales")
    String form(@PathVariable UUID id, Model model) {
        Product product = api.getProduct(id);
        return page(product, SellerProductController.myShop(api, product.shopId()), new SaleForm("", "", "", ""),
                model);
    }

    @PostMapping("/seller/products/{id}/flash-sales")
    String create(@PathVariable UUID id, @RequestParam String price, @RequestParam String quota,
            @RequestParam String startsAt, @RequestParam String endsAt, Model model) {
        Product product = api.getProduct(id);
        Shop shop = SellerProductController.myShop(api, product.shopId());
        var form = new SaleForm(price, quota, startsAt, endsAt);
        try {
            api.createFlashSale(toRequest(id, form));
            return "redirect:/seller/shops/" + shop.id() + "/products";
        } catch (ApiException ex) {
            if (!ex.isRejectedInput()) {
                throw ex;
            }
            model.addAttribute("formError", ex);
            return page(product, shop, form, model);
        }
    }

    private String page(Product product, Shop shop, SaleForm form, Model model) {
        model.addAttribute("product", product);
        model.addAttribute("shop", shop);
        model.addAttribute("form", form);
        return "seller/flash-sale";
    }

    /** What cannot be parsed is reported the way the API reports invalid fields. */
    private CreateFlashSale toRequest(UUID productId, SaleForm form) {
        List<String> errors = new ArrayList<>();
        BigDecimal price = null;
        Integer quota = null;
        try {
            price = new BigDecimal(form.price().trim());
        } catch (NumberFormatException ex) {
            errors.add("price: phải là một số, ví dụ 29000");
        }
        try {
            quota = Integer.valueOf(form.quota().trim());
        } catch (NumberFormatException ex) {
            errors.add("quota: phải là một số nguyên");
        }
        Instant startsAt = instant(form.startsAt(), "startsAt", errors);
        Instant endsAt = instant(form.endsAt(), "endsAt", errors);
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST.value(), "Dữ liệu không hợp lệ.", errors);
        }
        return new CreateFlashSale(productId, price, quota, startsAt, endsAt);
    }

    /** The form's local date and time in {@link #zone}, e.g. 20:00 in Vietnam is 13:00Z. */
    private Instant instant(String local, String field, List<String> errors) {
        try {
            return LocalDateTime.parse(local.trim()).atZone(zone).toInstant();
        } catch (DateTimeParseException ex) {
            errors.add(field + ": cần ngày và giờ, ví dụ 2026-12-20T20:00");
            return null;
        }
    }
}
