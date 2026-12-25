package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.domain.model.StoreFacts;
import com.dotran.oms.core.domain.id.StoreId;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.dotran.oms.cart.infrastructure.client.Fields.isComplete;
import static com.dotran.oms.cart.infrastructure.client.Fields.orEmpty;

/**
 * {@code cart-items} of stores-service as cart-service reads it (oms-workspace {@code integration.md}). Any field can be null.
 * A store or item without a field that is always set is left out, as one that is missing: nothing is known about it, and that
 * is never "not found".
 */
final class CartItemsMessage {

    static final String PATH = "/internal/v1/store/cart-items";

    private CartItemsMessage() {
    }

    record Response(List<Store> stores) {

        record Store(UUID storeId, Boolean found, String name, String merchantStatus, String currency, Boolean open,
                     List<String> reasons, List<Sku> skus) {

            @Override
            public String toString() {
                return "redacted";
            }
        }

        record Sku(String sku, Boolean found, UUID productId, String productName, String skuName, String thumbnailUrl,
                   BigDecimal price, String currency, String status, String productStatus) {

            @Override
            public String toString() {
                return "redacted";
            }
        }

        Map<StoreId, StoreFacts> facts() {
            Map<StoreId, StoreFacts> facts = new HashMap<>();
            for (Store store : orEmpty(stores)) {
                if (store != null && store.storeId() != null
                        && isComplete(store.found(), store.name(), store.merchantStatus(), store.open())) {
                    facts.put(StoreId.of(store.storeId()), new StoreFacts(store.found(), store.name(), store.merchantStatus(),
                            store.currency(), store.open(),
                            orEmpty(store.reasons()).stream().filter(Objects::nonNull).toList(), skus(store)));
                }
            }
            return facts;
        }

        private static Map<String, StoreFacts.SkuFacts> skus(Store store) {
            Map<String, StoreFacts.SkuFacts> facts = new HashMap<>();
            for (Sku sku : orEmpty(store.skus())) {
                if (sku != null && sku.sku() != null && isComplete(sku.found(), sku.productId(), sku.productName(),
                        sku.status(), sku.productStatus())) {
                    facts.put(sku.sku(), new StoreFacts.SkuFacts(sku.found(), sku.productId(), sku.productName(),
                            sku.skuName(), sku.thumbnailUrl(), sku.price(), sku.currency(), sku.status(), sku.productStatus()));
                }
            }
            return facts;
        }
    }
}
