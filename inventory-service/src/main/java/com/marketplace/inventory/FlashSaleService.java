package com.marketplace.inventory;

import com.marketplace.common.error.ConflictException;
import com.marketplace.common.error.NotFoundException;
import com.marketplace.common.error.UnprocessableException;
import com.marketplace.inventory.CatalogClient.ProductOwner;
import com.marketplace.inventory.FlashSaleDtos.CreateFlashSaleRequest;
import com.marketplace.inventory.FlashSaleDtos.FlashSaleResponse;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class FlashSaleService {

    private static final String ACTIVE_PRODUCT_INDEX = "uq_flash_sales_active_product";

    private final InventoryService inventory;
    private final StockItemRepository stockItems;
    private final FlashSaleRepository sales;
    private final ClaimStrategy claims;
    private final TransactionTemplate transactions;

    FlashSaleService(InventoryService inventory, StockItemRepository stockItems, FlashSaleRepository sales,
            ClaimStrategy claims, TransactionTemplate transactions) {
        this.inventory = inventory;
        this.stockItems = stockItems;
        this.sales = sales;
        this.claims = claims;
        this.transactions = transactions;
    }

    FlashSaleResponse create(CreateFlashSaleRequest request, String userId) {
        // Asked outside the transaction, like setAvailable: it is a remote call.
        ProductOwner product = inventory.requireOwner(request.productId(), userId);
        if (!request.startsAt().isAfter(Instant.now())) {
            throw new UnprocessableException("The sale must start in the future");
        }
        if (!request.endsAt().isAfter(request.startsAt())) {
            throw new UnprocessableException("The sale must end after it starts");
        }
        int quota = request.quota();
        try {
            FlashSale sale = transactions.execute(status -> {
                StockItem stock = stockItems.findForUpdate(request.productId()).orElse(null);
                if (stock == null || stock.getAvailable() < quota) {
                    throw new UnprocessableException(
                            "Not enough stock: %d available".formatted(stock == null ? 0 : stock.getAvailable()));
                }
                stock.moveToSale(quota);
                return sales.saveAndFlush(new FlashSale(request.productId(), product.shopId(), request.price(),
                        quota, request.startsAt(), request.endsAt()));
            });
            return toResponse(sale, Instant.now());
        } catch (DataIntegrityViolationException ex) {
            if (String.valueOf(ex.getMostSpecificCause().getMessage()).contains(ACTIVE_PRODUCT_INDEX)) {
                throw new ConflictException("Product %s already has a flash sale".formatted(request.productId()));
            }
            throw ex;
        }
    }

    List<FlashSaleResponse> list(UUID productId) {
        Instant now = Instant.now();
        return sales.findByProductIdAndStatusInOrderByStartsAtAsc(productId,
                Set.of(FlashSale.Status.SCHEDULED, FlashSale.Status.OPEN)).stream()
                .map(sale -> toResponse(sale, now))
                .filter(response -> response.status() != FlashSale.Status.ENDED)
                .toList();
    }

    FlashSaleResponse get(UUID id) {
        return sales.findById(id).map(sale -> toResponse(sale, Instant.now()))
                .orElseThrow(() -> new NotFoundException("Flash sale", id));
    }

    private FlashSaleResponse toResponse(FlashSale sale, Instant now) {
        FlashSale.Status status = sale.effectiveStatus(now);
        int remaining = status == FlashSale.Status.ENDED ? 0
                : claims.counter(sale.getId()).orElse(sale.getRemaining());
        return new FlashSaleResponse(sale.getId(), sale.getProductId(), sale.getShopId(), sale.getPrice(),
                sale.getQuota(), remaining, sale.getStartsAt(), sale.getEndsAt(), status);
    }
}
