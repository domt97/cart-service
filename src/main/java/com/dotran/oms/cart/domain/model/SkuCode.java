package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.InvalidFieldException;

/**
 * A SKU code as order-service accepts it at checkout (BR-ORD-14): 1–100 code points, not blank, no NUL (Postgres refuses it)
 * and no unpaired surrogate. Compared exactly.
 */
public record SkuCode(String value) {

    public static final int MAX_LENGTH = 100;

    public SkuCode {
        if (value == null || value.isBlank() || !Texts.storable(value, MAX_LENGTH)) {
            throw new InvalidFieldException("sku must be a text of 1 to 100 characters");
        }
    }

    @Override
    public String toString() {
        return "SkuCode[redacted]";
    }
}
