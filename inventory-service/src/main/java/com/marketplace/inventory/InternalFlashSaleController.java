package com.marketplace.inventory;

import com.marketplace.inventory.FlashSaleTerms.Terms;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Called by order-service with its own token, before it places a flash sale order. */
@RestController
@Validated
@RequestMapping("/internal/flash-sales")
class InternalFlashSaleController {

    record ClaimRequest(@NotBlank @Size(max = 64) String buyerId) {
    }

    record ClaimResponse(UUID flashSaleId, UUID productId, BigDecimal price) {
    }

    private final FlashSaleClaims claims;

    InternalFlashSaleController(FlashSaleClaims claims) {
        this.claims = claims;
    }

    @PostMapping("/{id}/claims")
    ClaimResponse claim(@PathVariable UUID id, @Valid @RequestBody ClaimRequest request) {
        Terms terms = claims.claim(id, request.buyerId());
        return new ClaimResponse(terms.saleId(), terms.productId(), terms.price());
    }

    /** Buy now failed after the claim and placed no order: the slot goes back. 204 whatever there was to undo. */
    @DeleteMapping("/{id}/claims/{buyerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(@PathVariable UUID id, @PathVariable @Size(max = 64) String buyerId) {
        claims.release(id, buyerId);
    }
}
