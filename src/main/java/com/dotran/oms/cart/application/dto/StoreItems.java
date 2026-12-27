package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.CartLine;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The items of one store to ask another service about. */
public record StoreItems(MerchantId merchantId, StoreId storeId, List<SkuCode> skus) {

    /** One entry per store, stores and items in the order they were added. */
    public static List<StoreItems> of(List<CartLine> lines) {
        Map<StoreId, StoreItems> byStore = new LinkedHashMap<>();
        for (CartLine line : lines) {
            byStore.computeIfAbsent(line.item().storeId(), store -> new StoreItems(line.item().merchantId(), store, new ArrayList<>()))
                    .skus().add(line.item().sku());
        }
        return List.copyOf(byStore.values());
    }
}
