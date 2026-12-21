package com.marketplace.web.api;

import com.marketplace.web.api.ApiDtos.Cart;
import com.marketplace.web.api.ApiDtos.CheckoutResult;
import com.marketplace.web.api.ApiDtos.CreateFlashSale;
import com.marketplace.web.api.ApiDtos.CreateProduct;
import com.marketplace.web.api.ApiDtos.CreateShop;
import com.marketplace.web.api.ApiDtos.FlashSale;
import com.marketplace.web.api.ApiDtos.OrderDetail;
import com.marketplace.web.api.ApiDtos.OrderSummary;
import com.marketplace.web.api.ApiDtos.Page;
import com.marketplace.web.api.ApiDtos.Product;
import com.marketplace.web.api.ApiDtos.RenameShop;
import com.marketplace.web.api.ApiDtos.SetQuantity;
import com.marketplace.web.api.ApiDtos.SetStock;
import com.marketplace.web.api.ApiDtos.ShopSummary;
import com.marketplace.web.api.ApiDtos.Shop;
import com.marketplace.web.api.ApiDtos.Stock;
import com.marketplace.web.api.ApiDtos.UpdateProduct;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.DeleteExchange;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;
import org.springframework.web.service.annotation.PutExchange;

/**
 * The marketplace API, called with the signed-in user's access token. Every error response
 * becomes an {@link ApiException}.
 */
@HttpExchange("/api")
public interface MarketplaceApi {

    // Catalog

    @GetExchange("/products")
    Page<Product> listProducts(@RequestParam(required = false) @Nullable UUID shopId,
            @RequestParam int page, @RequestParam int size);

    @GetExchange("/products/{id}")
    Product getProduct(@PathVariable UUID id);

    @GetExchange("/shops")
    Page<Shop> listShops(@RequestParam int page, @RequestParam int size);

    @GetExchange("/seller/shops")
    Page<Shop> listMyShops(@RequestParam int page, @RequestParam int size);

    @PostExchange("/shops")
    Shop createShop(@RequestBody CreateShop request);

    @PutExchange("/shops/{id}")
    Shop renameShop(@PathVariable UUID id, @RequestBody RenameShop request);

    @DeleteExchange("/shops/{id}")
    void deleteShop(@PathVariable UUID id);

    @PostExchange("/products")
    Product createProduct(@RequestBody CreateProduct request);

    @PutExchange("/products/{id}")
    Product updateProduct(@PathVariable UUID id, @RequestBody UpdateProduct request);

    @DeleteExchange("/products/{id}")
    void deleteProduct(@PathVariable UUID id);

    // Inventory

    @GetExchange("/inventory/{productId}")
    Stock getStock(@PathVariable UUID productId);

    @PutExchange("/inventory/{productId}")
    Stock setStock(@PathVariable UUID productId, @RequestBody SetStock request);

    /** The product's sales that are scheduled or open, earliest start first. */
    @GetExchange("/inventory/flash-sales")
    List<FlashSale> listFlashSales(@RequestParam UUID productId);

    @PostExchange("/inventory/flash-sales")
    FlashSale createFlashSale(@RequestBody CreateFlashSale request);

    // Cart and checkout

    @GetExchange("/cart")
    Cart getCart();

    @PutExchange("/cart/items/{productId}")
    Cart setCartQuantity(@PathVariable UUID productId, @RequestBody SetQuantity request);

    @DeleteExchange("/cart/items/{productId}")
    void removeCartItem(@PathVariable UUID productId);

    @PostExchange("/checkout")
    CheckoutResult checkout();

    // Orders

    @GetExchange("/orders")
    Page<OrderSummary> listMyOrders(@RequestParam int page, @RequestParam int size);

    @GetExchange("/orders/{id}")
    OrderDetail getOrder(@PathVariable UUID id);

    @GetExchange("/seller/shops/{shopId}/orders")
    Page<OrderDetail> listShopOrders(@PathVariable UUID shopId, @RequestParam MultiValueMap<String, String> filters,
            @RequestParam int page, @RequestParam int size);

    /** Blank {@code from} and {@code to} are left out, so the API picks its default range. */
    @GetExchange("/seller/shops/{shopId}/orders/summary")
    ShopSummary getShopSummary(@PathVariable UUID shopId, @RequestParam(required = false) @Nullable String from,
            @RequestParam(required = false) @Nullable String to);

    @PostExchange("/orders/{id}/confirm")
    OrderDetail confirmOrder(@PathVariable UUID id);

    @PostExchange("/orders/{id}/pay")
    OrderDetail pay(@PathVariable UUID id);

    @PostExchange("/orders/{id}/cancel")
    OrderDetail cancel(@PathVariable UUID id);

    /** "Mua ngay": claims a slot of the sale and places one order at the sale price. */
    @PostExchange("/flash-sales/{saleId}/orders")
    OrderDetail buyNow(@PathVariable UUID saleId);
}
