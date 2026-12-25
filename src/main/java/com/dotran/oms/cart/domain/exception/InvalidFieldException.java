package com.dotran.oms.cart.domain.exception;

/** A value a customer may not send. The message says the rule, never the value. */
public class InvalidFieldException extends RuntimeException {

    public InvalidFieldException(String rule) {
        super(rule);
    }
}
