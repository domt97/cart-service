package com.dotran.oms.cart.domain.model;

import com.dotran.oms.cart.domain.exception.InvalidFieldException;

/**
 * What the shopper tells the store about one item (BR-CRT-09): 1–100 code points, not blank, no NUL and no unpaired surrogate, as
 * order-service accepts it at checkout. Kept as it was typed. It may hold personal data: never logged.
 */
public record Note(String value) {

    public static final int MAX_LENGTH = 100;

    public Note {
        if (value == null || value.isBlank() || !Texts.storable(value, MAX_LENGTH)) {
            throw new InvalidFieldException("note must be a text of at most 100 characters");
        }
    }

    @Override
    public String toString() {
        return "Note[redacted]";
    }
}
