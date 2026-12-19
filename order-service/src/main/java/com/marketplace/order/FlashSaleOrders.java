package com.marketplace.order;

import com.marketplace.common.error.UnprocessableException;
import com.marketplace.common.tracing.TraceContexts;
import com.marketplace.order.OrderDtos.OrderResponse;
import com.marketplace.order.remote.Inventory;
import com.marketplace.order.remote.InventoryDtos.Claim;
import com.marketplace.order.remote.Catalog;
import com.marketplace.order.remote.CatalogDtos.Product;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "Buy now" (phase 5 design, 7.2): claims a slot from inventory, reads the product from the catalog service, both
 * outside any transaction, then writes the order, its ReserveStock and its OrderPlaced in one transaction. A
 * buyer has at most one order per sale (unique index): a second "Buy now", or one racing the first, gets that
 * order back. If no order comes of the claim (the catalog fails, the product is gone, inventory's answer is
 * lost), the slot is given back to inventory at once instead of waiting for the claim lease.
 */
@Service
class FlashSaleOrders {

    private static final Logger log = LoggerFactory.getLogger(FlashSaleOrders.class);

    private final Inventory inventory;
    private final Catalog catalog;
    private final OrderRepository orders;
    private final SagaCommands commands;
    private final OrderEvents events;
    private final TraceContexts traces;
    private final TransactionTemplate transaction;

    FlashSaleOrders(Inventory inventory, Catalog catalog, OrderRepository orders, SagaCommands commands,
            OrderEvents events, TraceContexts traces, PlatformTransactionManager transactionManager) {
        this.inventory = inventory;
        this.catalog = catalog;
        this.orders = orders;
        this.commands = commands;
        this.events = events;
        this.traces = traces;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    OrderResponse buyNow(UUID saleId, String buyerId) {
        Claim claim;
        try {
            claim = inventory.claim(saleId, buyerId);
        } catch (Inventory.ClaimUnknownException ex) {
            releaseUnlessOrdered(saleId, buyerId);
            throw ex;
        }
        try {
            return place(claim, buyerId);
        } catch (RuntimeException ex) {
            releaseUnlessOrdered(saleId, buyerId);
            throw ex;
        }
    }

    // A slot claimed for an order that was never placed would stay CLAIMED until the lease ends, and others would
    // see SOLD_OUT meanwhile. An order of this buyer for the sale (an earlier click) still needs its claim.
    // Never hides the failure the buyer is about to get: if this fails too, the claim lease returns the slot.
    private void releaseUnlessOrdered(UUID saleId, String buyerId) {
        try {
            Boolean ordered = transaction.execute(status ->
                    orders.findByFlashSaleIdAndBuyerId(saleId, buyerId).isPresent());
            if (!Boolean.TRUE.equals(ordered)) {
                inventory.release(saleId, buyerId);
            }
        } catch (RuntimeException ex) {
            log.warn("Could not check for an order of buyer {} in flash sale {}; the claim lease returns the slot: {}",
                    buyerId, saleId, ex.toString());
        }
    }

    private OrderResponse place(Claim claim, String buyerId) {
        UUID saleId = claim.flashSaleId();
        Product product = catalog.products(List.of(claim.productId())).get(claim.productId());
        if (product == null) {
            throw new UnprocessableException("The product of flash sale %s is no longer available".formatted(saleId));
        }
        try {
            return transaction.execute(status -> save(claim, buyerId, product));
        } catch (DataIntegrityViolationException ex) {
            // Another request of the same buyer placed the order first.
            Optional<OrderResponse> existing = transaction.execute(status -> orders
                    .findByFlashSaleIdAndBuyerId(claim.flashSaleId(), buyerId).map(OrderResponse::from));
            if (existing == null || existing.isEmpty()) {
                throw ex;
            }
            log.debug("Buyer {} already has an order for flash sale {}", buyerId, saleId);
            return existing.get();
        }
    }

    private OrderResponse save(Claim claim, String buyerId, Product product) {
        OrderLine line = new OrderLine(product.productId(), product.name(), claim.price(), 1);
        Order order = orders.save(Order.forFlashSale(claim.flashSaleId(), buyerId, product.shopId(),
                product.shopName(), product.ownerId(), line).tracedBy(traces.current()));
        commands.reserveStock(order);
        // The flush in publish is where a second order of the same buyer for the same sale fails.
        events.publish(order, "OrderPlaced");
        return OrderResponse.from(order);
    }
}
