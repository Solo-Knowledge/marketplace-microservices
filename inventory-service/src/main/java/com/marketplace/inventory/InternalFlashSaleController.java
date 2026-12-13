package com.marketplace.inventory;

import com.marketplace.inventory.FlashSaleTerms.Terms;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Called by order-service with its own token, before it places a flash sale order. */
@RestController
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
}
