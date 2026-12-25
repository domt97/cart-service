package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.domain.model.SkuCode;

import java.util.List;
import java.util.UUID;

/** What both services are asked: the items of a cart by store (oms-workspace {@code integration.md}). */
record ItemsRequest(List<Store> stores) {

    record Store(UUID merchantId, UUID storeId, List<String> skus) {

        @Override
        public String toString() {
            return "redacted";
        }
    }

    static ItemsRequest of(List<StoreItems> items) {
        return new ItemsRequest(items.stream().map(store -> new Store(store.merchantId().getValue(), store.storeId().getValue(),
                store.skus().stream().map(SkuCode::value).toList())).toList());
    }
}
