package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.InvalidFieldException;

/** Pieces of one item: 1–99 (BR-CRT-02). */
public record Quantity(int value) {

    public static final int MAX = 99;

    public Quantity {
        if (value < 1 || value > MAX) {
            throw new InvalidFieldException("quantity must be a whole number from 1 to 99");
        }
    }

    /** More of the same item: never above the maximum, and never an error. */
    public Quantity plus(Quantity more) {
        return new Quantity(Math.min(MAX, value + more.value));
    }

    public boolean isMaximum() {
        return value == MAX;
    }
}
