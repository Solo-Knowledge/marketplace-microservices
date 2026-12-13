package com.marketplace.inventory;

import com.marketplace.common.security.CurrentUser;
import com.marketplace.inventory.FlashSaleDtos.CreateFlashSaleRequest;
import com.marketplace.inventory.FlashSaleDtos.FlashSaleResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory/flash-sales")
class FlashSaleController {

    private final FlashSaleService flashSales;

    FlashSaleController(FlashSaleService flashSales) {
        this.flashSales = flashSales;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    FlashSaleResponse create(@Valid @RequestBody CreateFlashSaleRequest request) {
        return flashSales.create(request, CurrentUser.id());
    }

    @GetMapping
    List<FlashSaleResponse> list(@RequestParam UUID productId) {
        return flashSales.list(productId);
    }

    @GetMapping("/{id}")
    FlashSaleResponse get(@PathVariable UUID id) {
        return flashSales.get(id);
    }
}
