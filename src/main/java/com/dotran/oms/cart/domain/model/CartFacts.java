package com.dotran.oms.cart.domain.model;

import com.dotran.oms.core.domain.id.StoreId;

import java.util.Map;
import java.util.Optional;

/** What the other services say about a cart now. A store or item that is missing here is unknown, never "not found". */
public record CartFacts(Map<StoreId, StoreFacts> stores, Map<StoreId, Map<String, StockFacts>> stock) {

    public static final CartFacts UNKNOWN = new CartFacts(Map.of(), Map.of());

    Optional<StoreFacts> store(StoreId store) {
        return Optional.ofNullable(stores.get(store));
    }

    Optional<StockFacts> stockOf(Item item) {
        return Optional.ofNullable(stock.get(item.storeId())).map(bySku -> bySku.get(item.sku().value()));
    }

    @Override
    public String toString() {
        return "CartFacts[redacted]";
    }
}
