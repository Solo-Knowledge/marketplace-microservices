package com.marketplace.order;

import com.marketplace.common.security.CurrentUser;
import com.marketplace.order.OrderDtos.OrderResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FlashSaleOrderController {

    private final FlashSaleOrders flashSaleOrders;

    FlashSaleOrderController(FlashSaleOrders flashSaleOrders) {
        this.flashSaleOrders = flashSaleOrders;
    }

    /** "Buy now": 200 with the order, the first time and every time after (one order per buyer per sale). */
    @PostMapping("/api/flash-sales/{saleId}/orders")
    OrderResponse buyNow(@PathVariable UUID saleId) {
        return flashSaleOrders.buyNow(saleId, CurrentUser.id());
    }
}
