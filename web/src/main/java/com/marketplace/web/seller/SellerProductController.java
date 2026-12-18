package com.marketplace.web.seller;

import com.marketplace.web.PageLinks;
import com.marketplace.web.api.ApiDtos.CreateProduct;
import com.marketplace.web.api.ApiDtos.Product;
import com.marketplace.web.api.ApiDtos.SetStock;
import com.marketplace.web.api.ApiDtos.Shop;
import com.marketplace.web.api.ApiDtos.Stock;
import com.marketplace.web.api.ApiDtos.UpdateProduct;
import com.marketplace.web.api.ApiException;
import com.marketplace.web.api.MarketplaceApi;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * Products and stock of one of the seller's shops. Stock is read one product at a time (at most
 * a page of 20). A product has no stock row until its seller sets one, so 404 means "not set yet".
 */
@Controller
class SellerProductController {

    /** Shops looked up to name the shop and to keep sellers on their own shops' pages. */
    static final int SHOP_LIMIT = 100;

    private final MarketplaceApi api;

    SellerProductController(MarketplaceApi api) {
        this.api = api;
    }

    /** A product row: the stock is null until the seller sets it for the first time. */
    /** {@code stockUnknown}: inventory did not answer, so the stock may or may not be set. */
    record Row(Product product, @Nullable Stock stock, boolean stockUnknown) {
    }

    @GetMapping("/seller/shops/{shopId}/products")
    String products(@PathVariable UUID shopId, @RequestParam(defaultValue = "0") int page, Model model) {
        return page(myShop(api, shopId), Math.max(page, 0), new ProductForm("", "", ""), model);
    }

    @PostMapping("/seller/shops/{shopId}/products")
    String create(@PathVariable UUID shopId, @RequestParam String name,
            @RequestParam(defaultValue = "") String description, @RequestParam String price, Model model) {
        Shop shop = myShop(api, shopId);
        var form = new ProductForm(name, description, price);
        try {
            api.createProduct(new CreateProduct(shopId, name, blankToNull(description), parsePrice(price)));
            return "redirect:/seller/shops/" + shopId + "/products";
        } catch (ApiException ex) {
            if (!ex.isRejectedInput()) {
                throw ex;
            }
            model.addAttribute("formError", ex);
            return page(shop, 0, form, model);
        }
    }

    @PostMapping("/seller/products/{id}")
    String update(@PathVariable UUID id, @RequestParam String name,
            @RequestParam(defaultValue = "") String description, @RequestParam String price, Model model) {
        Product product = api.updateProduct(id, new UpdateProduct(name, blankToNull(description), parsePrice(price)));
        Row row = row(product);
        model.addAttribute("product", product);
        model.addAttribute("stock", row.stock());
        model.addAttribute("stockUnknown", row.stockUnknown());
        return "seller/products :: product-row";
    }

    /** Empty body: HTMX swaps the row out. */
    @DeleteMapping("/seller/products/{id}")
    @ResponseBody
    String delete(@PathVariable UUID id) {
        api.deleteProduct(id);
        return "";
    }

    @PostMapping("/seller/products/{id}/stock")
    String setStock(@PathVariable UUID id, @RequestParam int available, Model model) {
        model.addAttribute("stock", api.setStock(id, new SetStock(available)));
        model.addAttribute("productId", id);
        return "seller/products :: stock-cell";
    }

    /** What the seller typed, shown again when the API rejects it. */
    record ProductForm(String name, String description, String price) {
    }

    private String page(Shop shop, int page, ProductForm form, Model model) {
        var products = api.listProducts(shop.id(), page, SellerShopController.PAGE_SIZE);
        List<Row> rows = products.content().stream().map(this::row).toList();
        model.addAttribute("shop", shop);
        model.addAttribute("products", products);
        model.addAttribute("rows", rows);
        model.addAttribute("form", form);
        model.addAttribute("pageLink", PageLinks.prefix("/seller/shops/" + shop.id() + "/products", Map.of()));
        return "seller/products";
    }

    // Products come from the catalog service, stock from the inventory service: if inventory is down the page
    // still lists the products, with their stock marked unknown.
    private Row row(Product product) {
        try {
            return new Row(product, api.getStock(product.id()), false);
        } catch (ApiException ex) {
            if (ex.status() == HttpStatus.NOT_FOUND.value()) {
                return new Row(product, null, false);
            }
            if (ex.status() >= 500) {
                return new Row(product, null, true);
            }
            throw ex;
        }
    }

    /**
     * The shop, if it is one of the caller's. Only for display and to keep the seller on their own
     * shops' pages; the API still checks ownership on every change.
     */
    static Shop myShop(MarketplaceApi api, UUID shopId) {
        return api.listMyShops(0, SHOP_LIMIT).content().stream()
                .filter(shop -> shop.id().equals(shopId))
                .findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND.value(),
                        "Không tìm thấy shop này trong danh sách shop của bạn", List.of()));
    }

    private static @Nullable String blankToNull(String value) {
        return value.isBlank() ? null : value;
    }

    /** Not a number is reported the way the API reports an invalid price. */
    private static BigDecimal parsePrice(String price) {
        try {
            return new BigDecimal(price.trim());
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST.value(), "Dữ liệu không hợp lệ.",
                    List.of("price: phải là một số, ví dụ 19.99"));
        }
    }
}
