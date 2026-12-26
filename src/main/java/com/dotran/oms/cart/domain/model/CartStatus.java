package com.dotran.oms.cart.domain.model;

/** The state of a cart that is not closed. The names are the API's codes and the values in the table. */
public enum CartStatus {
    ACTIVE,
    /** An order is being placed from it: it cannot change, and the 7 days do not count (BR-CRT-04, ADR 0011). */
    CHECKING_OUT
}
