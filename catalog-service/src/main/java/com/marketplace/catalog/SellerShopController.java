package com.marketplace.catalog;

import static org.springframework.data.domain.Sort.Direction.DESC;

import com.marketplace.catalog.ShopDtos.ShopResponse;
import com.marketplace.common.security.CurrentUser;
import com.marketplace.common.web.PageResponse;
import com.marketplace.common.web.SortAllowList;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Shops seen from their owner's side; {@code /api/seller/**} is restricted to sellers. */
@RestController
class SellerShopController {

    private final ShopService shopService;

    SellerShopController(ShopService shopService) {
        this.shopService = shopService;
    }

    @GetMapping("/api/seller/shops")
    PageResponse<ShopResponse> listMine(
            @PageableDefault(size = 20, sort = "createdAt", direction = DESC) Pageable pageable) {
        SortAllowList.check(pageable, ShopController.SORTABLE);
        return shopService.listOwnedBy(CurrentUser.id(), pageable);
    }
}
