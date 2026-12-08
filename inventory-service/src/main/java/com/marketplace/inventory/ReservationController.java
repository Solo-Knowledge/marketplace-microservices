package com.marketplace.inventory;

import com.marketplace.inventory.InventoryDtos.ReserveRequest;
import com.marketplace.inventory.InventoryDtos.ReserveResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Called by the order module only (role {@code service}). Every call is safe to repeat. */
@RestController
@RequestMapping("/internal/reservations")
class ReservationController {

    private final ReservationService reservations;

    ReservationController(ReservationService reservations) {
        this.reservations = reservations;
    }

    @PostMapping
    ReserveResponse reserve(@Valid @RequestBody ReserveRequest request) {
        return ReserveResponse.from(reservations.reserve(request.orderId(), request.toLines()));
    }

    @PostMapping("/{orderId}/commit")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void commit(@PathVariable UUID orderId) {
        reservations.commit(orderId);
    }

    @PostMapping("/{orderId}/release")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(@PathVariable UUID orderId) {
        reservations.release(orderId);
    }
}
