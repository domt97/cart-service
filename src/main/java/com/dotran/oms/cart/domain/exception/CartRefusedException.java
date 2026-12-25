package com.dotran.oms.cart.domain.exception;

import lombok.Getter;

/** A refused call. The message is the code only: Spring may log an exception that is thrown inside a transaction. */
@Getter
public class CartRefusedException extends RuntimeException {

    private final Refusal refusal;

    public CartRefusedException(Refusal refusal) {
        super(refusal.name());
        this.refusal = refusal;
    }
}
