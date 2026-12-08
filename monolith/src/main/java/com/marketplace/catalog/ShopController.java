package com.marketplace.catalog;

import static org.springframework.data.domain.Sort.Direction.DESC;

import com.marketplace.catalog.ShopDtos.CreateShopRequest;
import com.marketplace.catalog.ShopDtos.ShopResponse;
import com.marketplace.catalog.ShopDtos.UpdateShopRequest;
import com.marketplace.common.web.PageResponse;
import com.marketplace.common.web.SortAllowList;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/shops")
class ShopController {

    private static final Set<String> SORTABLE =
            Set.of("id", "name", "slug", "createdAt", "updatedAt");

    private final ShopService shopService;

    ShopController(ShopService shopService) {
        this.shopService = shopService;
    }

    @PostMapping
    ResponseEntity<ShopResponse> create(@Valid @RequestBody CreateShopRequest request) {
        ShopResponse shop = shopService.create(request);
        return ResponseEntity.created(URI.create("/api/shops/" + shop.id())).body(shop);
    }

    @GetMapping
    PageResponse<ShopResponse> list(
            @PageableDefault(size = 20, sort = "createdAt", direction = DESC) Pageable pageable) {
        SortAllowList.check(pageable, SORTABLE);
        return shopService.list(pageable);
    }

    @GetMapping("/{id}")
    ShopResponse get(@PathVariable UUID id) {
        return shopService.get(id);
    }

    @PutMapping("/{id}")
    ShopResponse rename(@PathVariable UUID id, @Valid @RequestBody UpdateShopRequest request) {
        return shopService.rename(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        shopService.delete(id);
    }
}
