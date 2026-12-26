package com.dotran.oms.cart.domain.model;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.Objects;

/** @param orderNumber the number the customer knows the order by (BR-ORD-10) */
public record PlacedOrder(OrderId orderId, MerchantId merchantId, StoreId storeId, String orderNumber) {

    private static final int NUMBER_LENGTH = 100;

    public PlacedOrder {
        Objects.requireNonNull(orderId);
        Objects.requireNonNull(merchantId);
        Objects.requireNonNull(storeId);
        if (orderNumber == null || orderNumber.isBlank() || !Texts.storable(orderNumber, NUMBER_LENGTH)) {
            throw new IllegalArgumentException("not an order number");
        }
    }

    @Override
    public String toString() {
        return "PlacedOrder[" + orderId.getValue() + "]";
    }
}
