package com.marketplace.inventory;

import com.marketplace.catalog.CatalogApi;
import com.marketplace.common.error.NotFoundException;
import com.marketplace.inventory.InventoryDtos.StockResponse;
import com.marketplace.inventory.ReservationResult.Insufficient;
import com.marketplace.inventory.ReservationResult.Reserved;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class InventoryService implements InventoryApi {

    private final StockItemRepository stockItems;
    private final ReservationRepository reservations;
    private final CatalogApi catalog;

    InventoryService(StockItemRepository stockItems, ReservationRepository reservations, CatalogApi catalog) {
        this.stockItems = stockItems;
        this.reservations = reservations;
        this.catalog = catalog;
    }

    StockResponse get(UUID productId) {
        return StockResponse.from(require(productId));
    }

    @Transactional
    StockResponse setAvailable(UUID productId, int available, String userId) {
        StockItem item = require(productId);
        if (!catalog.isShopOwner(item.getShopId(), userId)) {
            throw new AccessDeniedException("Product %s belongs to another seller".formatted(productId));
        }
        item.setAvailable(available);
        return StockResponse.from(item);
    }

    // Safe to run twice: the event registry redelivers what it could not mark as completed.
    @Transactional
    void createIfAbsent(UUID productId, UUID shopId) {
        if (!stockItems.existsById(productId)) {
            stockItems.save(new StockItem(productId, shopId));
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ReservationResult reserve(UUID orderId, List<ReservationLine> lines) {
        // Sorted by product id: every transaction then locks stock rows in the same order, so two
        // orders for the same products cannot deadlock.
        Map<UUID, Integer> wanted = lines.stream().collect(Collectors.toMap(
                ReservationLine::productId, ReservationLine::quantity, Integer::sum, TreeMap::new));
        Map<UUID, StockItem> items = new LinkedHashMap<>();
        List<UUID> shortOf = new ArrayList<>();
        wanted.forEach((productId, quantity) -> {
            var item = stockItems.findById(productId).orElse(null);
            if (item == null || item.getAvailable() < quantity) {
                shortOf.add(productId);
            } else {
                items.put(productId, item);
            }
        });
        if (!shortOf.isEmpty()) {
            return new Insufficient(List.copyOf(shortOf));
        }
        wanted.forEach((productId, quantity) -> {
            items.get(productId).reserve(quantity);
            reservations.save(new Reservation(orderId, productId, quantity));
        });
        // Write now: a conflict shows up before the caller charges anyone.
        stockItems.flush();
        return new Reserved();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void commit(UUID orderId) {
        for (Reservation reservation : openReservations(orderId)) {
            require(reservation.getProductId()).commit(reservation.getQuantity());
            reservation.markCommitted();
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(UUID orderId) {
        for (Reservation reservation : openReservations(orderId)) {
            require(reservation.getProductId()).release(reservation.getQuantity());
            reservation.markReleased();
        }
    }

    private List<Reservation> openReservations(UUID orderId) {
        return reservations.findByOrderIdAndStatusOrderByProductId(orderId, Reservation.Status.RESERVED);
    }

    private StockItem require(UUID productId) {
        return stockItems.findById(productId).orElseThrow(() -> new NotFoundException("Stock item", productId));
    }
}
