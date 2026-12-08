package com.marketplace.web.buyer;

import com.marketplace.web.api.ApiDtos.Cart;
import com.marketplace.web.api.ApiDtos.SetQuantity;
import com.marketplace.web.api.MarketplaceApi;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The buyer's cart and checkout. Prices, totals and limits all come from the API. */
@Controller
class CartPageController {

    private final MarketplaceApi api;

    CartPageController(MarketplaceApi api) {
        this.api = api;
    }

    @GetMapping("/cart")
    String cart(Model model) {
        model.addAttribute("cart", api.getCart());
        return "buyer/cart";
    }

    /**
     * Adds to what is already in the cart. The API sets a quantity rather than adding one, so the
     * current quantity is read first; the API still enforces the limit on the sum.
     */
    @PostMapping("/cart/items/{productId}")
    String add(@PathVariable UUID productId, @RequestParam(defaultValue = "1") int quantity, Model model) {
        int current = api.getCart().quantityOf(productId);
        api.setCartQuantity(productId, new SetQuantity(current + quantity));
        model.addAttribute("message", "Đã thêm vào giỏ");
        return "fragments/alert :: alert";
    }

    @PutMapping("/cart/items/{productId}")
    String setQuantity(@PathVariable UUID productId, @RequestParam int quantity, Model model) {
        return cartBody(api.setCartQuantity(productId, new SetQuantity(quantity)), model);
    }

    @DeleteMapping("/cart/items/{productId}")
    String remove(@PathVariable UUID productId, Model model) {
        api.removeCartItem(productId);
        return cartBody(api.getCart(), model);
    }

    @PostMapping("/checkout")
    String checkout(Model model) {
        model.addAttribute("result", api.checkout());
        model.addAttribute("shopNames", ProductPageController.shopNames(api));
        return "buyer/checkout-result";
    }

    private static String cartBody(Cart cart, Model model) {
        model.addAttribute("cart", cart);
        return "buyer/cart :: cart-body";
    }
}
