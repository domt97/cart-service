package com.dotran.oms.cart.application.dto;

import java.util.UUID;

/** What is stored about a checkout. {@code checkoutId} is null while it is {@code PLACING}. */
public record StoredCheckout(Status status, UUID checkoutId) {

    /** The names are the values in the table. */
    public enum Status { PLACING, PLACED, REJECTED }
}
