package com.dotran.oms.cart.domain.model;

import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;

import java.util.Objects;

/** One checkout: a cart in the version that was ordered (BR-ORD-05). The customer is no part of the key, but is always checked with it. */
public record CheckoutKey(CustomerId customerId, CartId cartId, long cartVersion) {

    public CheckoutKey {
        Objects.requireNonNull(customerId);
        Objects.requireNonNull(cartId);
        if (cartVersion < 0) {
            throw new IllegalArgumentException("A version is never negative");
        }
    }
}
