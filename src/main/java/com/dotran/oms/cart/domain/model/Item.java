package com.dotran.oms.cart.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.Objects;

/** What a customer puts into the cart: one SKU of one store, with the product the page showed it for. */
public record Item(MerchantId merchantId, StoreId storeId, ProductId productId, SkuCode sku) {

    public Item {
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(storeId, "storeId");
        Objects.requireNonNull(productId, "productId");
        Objects.requireNonNull(sku, "sku");
    }

    /** The same place in a cart: a store's code names one line, whatever product it belongs to. */
    public boolean hasCodeOf(Item other) {
        return storeId.equals(other.storeId) && sku.equals(other.sku);
    }
}
