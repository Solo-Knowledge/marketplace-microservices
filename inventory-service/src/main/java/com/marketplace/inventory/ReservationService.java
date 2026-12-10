package com.marketplace.inventory;

import com.marketplace.common.error.NotFoundException;
import com.marketplace.inventory.ReservationResult.Insufficient;
import com.marketplace.inventory.ReservationResult.Released;
import com.marketplace.inventory.ReservationResult.Reserved;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reserves, commits and releases stock for an order. Every call is safe to repeat with the same order
 * id, because commands are delivered at least once. Each call runs in the caller's transaction, so the
 * caller can record the message as processed and write its reply atomically with the stock change; a lost
 * race on a stock row surfaces as an {@link org.springframework.dao.OptimisticLockingFailureException}
 * for the caller to retry. Commit and release lock the rows instead, so they never lose one.
 */
@Service
class ReservationService {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    private final StockItemRepository stockItems;
    private final ReservationRepository reservations;
    private final ReleasedOrderRepository releasedOrders;

    ReservationService(StockItemRepository stockItems, ReservationRepository reservations,
            ReleasedOrderRepository releasedOrders) {
        this.stockItems = stockItems;
        this.reservations = reservations;
        this.releasedOrders = releasedOrders;
    }

    /** Reserves every line or, if any is short, nothing at all. */
    @Transactional(propagation = Propagation.MANDATORY)
    ReservationResult reserve(UUID orderId, List<ReservationLine> lines) {
        return reserveOnce(orderId, lines);
    }

    /** Turns the order's reservations into a sale. Does nothing if there are none left. */
    @Transactional(propagation = Propagation.MANDATORY)
    void commit(UUID orderId) {
        List<Reservation> open = openReservations(orderId);
        if (open.isEmpty() && reservations.existsByOrderIdAndStatus(orderId, Reservation.Status.RELEASED)) {
            log.error("Order {} committed after its reservation was released; reconcile manually", orderId);
            return;
        }
        for (Reservation reservation : open) {
            lock(reservation.getProductId()).commit(reservation.getQuantity());
            reservation.markCommitted();
        }
    }

    /**
     * Returns the order's reserved stock, and remembers the order as released: a release can overtake a
     * slow reserve, which must then hold nothing.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void release(UUID orderId) {
        if (!releasedOrders.existsById(orderId)) {
            releasedOrders.save(new ReleasedOrder(orderId));
        }
        for (Reservation reservation : openReservations(orderId)) {
            lock(reservation.getProductId()).release(reservation.getQuantity());
            reservation.markReleased();
        }
    }

    private ReservationResult reserveOnce(UUID orderId, List<ReservationLine> lines) {
        // Already reserved (and maybe committed or released since): the first call got through.
        if (reservations.existsByOrderId(orderId)) {
            return new Reserved();
        }
        // Released before this reserve arrived: the order is cancelled, holding stock for it would strand it.
        if (releasedOrders.existsById(orderId)) {
            log.warn("Reserve for order {} arrived after its release; holding nothing", orderId);
            return new Released();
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

    // The reservation rows are locked first, before any stock row: a commit racing the TTL release (or any
    // two settlements of one order) then waits here and finds nothing left to settle, instead of applying a
    // second time. Every caller takes reservation rows before stock rows, so this adds no deadlock.
    // The stock rows are then sorted here, not by the database: PostgreSQL orders UUIDs differently from
    // UUID.compareTo, and reserve writes its rows in UUID.compareTo order. Two orders would let a reserve and
    // a release over the same products deadlock.
    private List<Reservation> openReservations(UUID orderId) {
        return reservations.findByOrderIdAndStatusOrderByIdAsc(orderId, Reservation.Status.RESERVED).stream()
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
