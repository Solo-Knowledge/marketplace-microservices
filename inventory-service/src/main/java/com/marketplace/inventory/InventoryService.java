package com.marketplace.inventory;

import com.marketplace.common.error.NotFoundException;
import com.marketplace.inventory.CatalogClient.ProductOwner;
import com.marketplace.inventory.InventoryDtos.StockResponse;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Stock levels set by sellers. A product has no stock row until its seller sets one: the row is
 * created then, with the shop the catalog reports.
 */
@Service
class InventoryService {

    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);

    private final StockItemRepository stockItems;
    private final CatalogClient catalog;
    private final TransactionTemplate transactions;

    InventoryService(StockItemRepository stockItems, CatalogClient catalog, TransactionTemplate transactions) {
        this.stockItems = stockItems;
        this.catalog = catalog;
        this.transactions = transactions;
    }

    StockResponse get(UUID productId) {
        return stockItems.findById(productId).map(StockResponse::from)
                .orElseThrow(() -> new NotFoundException("Stock item", productId));
    }

    StockResponse setAvailable(UUID productId, int available, String userId) {
        ProductOwner product = requireOwner(productId, userId);
        return transactions.execute(status -> {
            StockItem item = stockItems.findById(productId)
                    .orElseGet(() -> stockItems.save(new StockItem(productId, product.shopId())));
            item.setAvailable(available);
            return StockResponse.from(stockItems.saveAndFlush(item));
        });
    }

    /** Asked every time, outside any transaction: ownership can change in the catalog. */
    ProductOwner requireOwner(UUID productId, String userId) {
        ProductOwner product = owner(productId);
        if (!userId.equals(product.ownerId())) {
            throw new AccessDeniedException("Product %s belongs to another seller".formatted(productId));
        }
        return product;
    }

    private ProductOwner owner(UUID productId) {
        try {
            return catalog.product(productId);
        } catch (HttpClientErrorException.NotFound ex) {
            throw new NotFoundException("Product", productId);
        } catch (RuntimeException ex) {
            // Timeout, refused connection, 5xx or no token: the seller can only try again later.
            log.warn("Catalog lookup for product {} failed: {}", productId, ex.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Catalog is not responding", ex);
        }
    }
}
