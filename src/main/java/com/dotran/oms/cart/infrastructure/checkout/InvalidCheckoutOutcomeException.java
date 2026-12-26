package com.dotran.oms.cart.infrastructure.checkout;

/** What order-service said cannot be an outcome. The message names the field, never its value: it is logged. */
public class InvalidCheckoutOutcomeException extends RuntimeException {

    public InvalidCheckoutOutcomeException(String field) {
        super(field);
    }
}
