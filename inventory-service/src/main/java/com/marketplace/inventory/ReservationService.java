package com.marketplace.inventory;

import com.marketplace.common.error.ConflictException;
import com.marketplace.common.error.NotFoundException;
import com.marketplace.inventory.ReservationResult.Insufficient;
import com.marketplace.inventory.ReservationResult.Reserved;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reserves, commits and releases stock for an order. Every call is safe to repeat with the same order
 * id, because the caller retries after a timeout without knowing whether its first call got through.
 * Reserve retries a lost race on a stock row itself, each attempt in its own transaction; commit and
 * release lock the rows instead, so they never lose one.
 */
@Service
class ReservationService {

    // One try and three retries.
    private static final int MAX_ATTEMPTS = 4;

    private final StockItemRepository stockItems;
    private final ReservationRepository reservations;
    private final ReleasedOrderRepository releasedOrders;
    private final TransactionTemplate transactions;

    ReservationService(StockItemRepository stockItems, ReservationRepository reservations,
            ReleasedOrderRepository releasedOrders, TransactionTemplate transactions) {
        this.stockItems = stockItems;
        this.reservations = reservations;
        this.releasedOrders = releasedOrders;
        this.transactions = transactions;
    }

    /** Reserves every line or, if any is short, nothing at all. */
    ReservationResult reserve(UUID orderId, List<ReservationLine> lines) {
        return withRetry(() -> transactions.execute(status -> reserveOnce(orderId, lines)));
    }

    /** Turns the order's reservations into a sale. Does nothing if there are none left. */
    void commit(UUID orderId) {
        transactions.executeWithoutResult(status -> {
            for (Reservation reservation : openReservations(orderId)) {
                lock(reservation.getProductId()).commit(reservation.getQuantity());
                reservation.markCommitted();
            }
        });
    }

    /**
     * Returns the order's reserved stock, and remembers the order as released: the caller releases after
     * giving up on a slow reserve, which may still arrive later and must then hold nothing.
     */
    void release(UUID orderId) {
        transactions.executeWithoutResult(status -> {
            if (!releasedOrders.existsById(orderId)) {
                releasedOrders.save(new ReleasedOrder(orderId));
            }
            for (Reservation reservation : openReservations(orderId)) {
                lock(reservation.getProductId()).release(reservation.getQuantity());
                reservation.markReleased();
            }
        });
    }

    private ReservationResult reserveOnce(UUID orderId, List<ReservationLine> lines) {
        // Already reserved (and maybe committed or released since): the first call got through.
        if (reservations.existsByOrderId(orderId)) {
            return new Reserved();
        }
        // Released before this reserve arrived: the order is cancelled, holding stock for it would strand it.
        if (releasedOrders.existsById(orderId)) {
            throw new ConflictException("Order " + orderId + " was already released");
        }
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
        // Write now, so a conflict surfaces inside this attempt.
        stockItems.flush();
        return new Reserved();
    }

    private <T> T withRetry(Supplier<T> attempt) {
        for (int i = 1; i < MAX_ATTEMPTS; i++) {
            try {
                return attempt.get();
            } catch (OptimisticLockingFailureException ex) {
                // The transaction rolled back as a whole; read the stock again and start over.
            }
        }
        try {
            return attempt.get();
        } catch (OptimisticLockingFailureException ex) {
            throw new ConflictException("Stock is changing too fast, try again");
        }
    }

    // Sorted here, not by the database: PostgreSQL orders UUIDs differently from UUID.compareTo, and
    // reserve writes its rows in UUID.compareTo order. Two orders would let a reserve and a release
    // over the same products deadlock.
    private List<Reservation> openReservations(UUID orderId) {
        return reservations.findByOrderIdAndStatus(orderId, Reservation.Status.RESERVED).stream()
                .sorted(Comparator.comparing(Reservation::getProductId))
                .toList();
    }

    // Commit and release must not fail on a race: the order is already paid or already cancelled.
    // Rows are locked in product id order (see openReservations), the same order reserve writes them.
    private StockItem lock(UUID productId) {
        return stockItems.findForUpdate(productId)
                .orElseThrow(() -> new NotFoundException("Stock item", productId));
    }
}
