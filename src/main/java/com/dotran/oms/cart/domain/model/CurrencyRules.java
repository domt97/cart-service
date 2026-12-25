package com.dotran.oms.cart.domain.model;

import lombok.experimental.UtilityClass;

import java.util.Currency;
import java.util.OptionalInt;

/** As order-service's class of this name, so that the cart shows the amounts a checkout will have (BR-ORD-04). */
@UtilityClass
class CurrencyRules {

    /** Empty for a code that is not ISO 4217, and for one without minor units (XXX, XAU): its amounts cannot be rounded. */
    static OptionalInt minorUnits(String code) {
        if (code == null) {
            return OptionalInt.empty();
        }
        try {
            int digits = Currency.getInstance(code).getDefaultFractionDigits();
            return digits < 0 ? OptionalInt.empty() : OptionalInt.of(digits);
        } catch (IllegalArgumentException e) {
            return OptionalInt.empty();
        }
    }
}
