package com.dotran.oms.cart.support;

import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.ItemSnapshot;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;

import java.math.BigDecimal;

public final class TestItems {

    private TestItems() {
    }

    public static Item item(StoreId store, String sku) {
        return new Item(MerchantId.newMerchantId(), store, ProductId.newProductId(), new SkuCode(sku));
    }

    public static ItemSnapshot priced(String price) {
        return new ItemSnapshot("Tea House", "Green tea", "Large", "https://img/tea.webp", new BigDecimal(price), "VND");
    }
}
