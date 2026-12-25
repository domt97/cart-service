package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.domain.model.StockFacts;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.dotran.oms.cart.infrastructure.client.Fields.isComplete;
import static com.dotran.oms.cart.infrastructure.client.Fields.orEmpty;

/** {@code availability} of inventory-service, read as {@link CartItemsMessage}. */
final class AvailabilityMessage {

    static final String PATH = "/internal/v1/inventory/availability";

    private AvailabilityMessage() {
    }

    record Response(List<Store> stores) {

        record Store(UUID storeId, List<Sku> skus) {
        }

        record Sku(String sku, Boolean found, UUID productId, Boolean orderable, Integer available) {

            @Override
            public String toString() {
                return "redacted";
            }
        }

        Map<StoreId, Map<String, StockFacts>> facts() {
            Map<StoreId, Map<String, StockFacts>> facts = new HashMap<>();
            for (Store store : orEmpty(stores)) {
                if (store != null && store.storeId() != null) {
                    facts.put(StoreId.of(store.storeId()), skus(store));
                }
            }
            return facts;
        }

        private static Map<String, StockFacts> skus(Store store) {
            Map<String, StockFacts> facts = new HashMap<>();
            for (Sku sku : orEmpty(store.skus())) {
                if (sku != null && sku.sku() != null
                        && isComplete(sku.found(), sku.productId(), sku.orderable(), sku.available())) {
                    facts.put(sku.sku(), sku.found() ? new StockFacts(true, sku.productId(), sku.orderable(), sku.available())
                            : new StockFacts(false, null, false, 0));
                }
            }
            return facts;
        }
    }
}
