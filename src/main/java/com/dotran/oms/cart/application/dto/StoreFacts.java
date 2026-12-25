package com.dotran.oms.cart.application.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What stores-service says about one store and its items, raw (integration.md, {@code cart-items}): statuses are texts, so a
 * new one never breaks the reading.
 *
 * @param found false: no such store of this merchant; every fact is null. Else name, merchant status and open are set
 * @param skus  by code
 */
public record StoreFacts(boolean found, String name, String merchantStatus, String currency, Boolean open,
                         List<String> reasons, Map<String, SkuFacts> skus) {

    @Override
    public String toString() {
        return "StoreFacts[redacted]";
    }

    /** @param found false: the store has no such code, or it was removed; every fact is null. Else the product
     *              id and name and both statuses are set */
    public record SkuFacts(boolean found, UUID productId, String productName, String skuName, String thumbnailUrl,
                           BigDecimal price, String currency, String status, String productStatus) {

        private static final String ACTIVE = "ACTIVE";

        /** On sale (BR-CAT-01): the product and the SKU are active. Not whether it can be bought right now. */
        public boolean onSale() {
            return found && ACTIVE.equals(status) && ACTIVE.equals(productStatus);
        }

        @Override
        public String toString() {
            return "SkuFacts[redacted]";
        }
    }
}
