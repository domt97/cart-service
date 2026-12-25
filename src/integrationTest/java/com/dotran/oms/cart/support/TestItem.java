package com.dotran.oms.cart.support;

import java.util.UUID;

public record TestItem(UUID merchantId, UUID storeId, UUID productId, String sku) {

    public static TestItem of(String sku) {
        return new TestItem(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), sku);
    }

    /** Another item of the same store. */
    public TestItem and(String otherSku) {
        return new TestItem(merchantId, storeId, UUID.randomUUID(), otherSku);
    }
}
