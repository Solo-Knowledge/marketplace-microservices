package com.marketplace.catalog;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** What other modules may ask the catalog. */
public interface CatalogApi {

    /** Ids that do not exist are absent from the result. */
    Map<UUID, ProductSnapshot> findProducts(Collection<UUID> ids);

    boolean isShopOwner(UUID shopId, String userId);
}
