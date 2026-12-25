package com.dotran.oms.cart.domain.model;

import lombok.experimental.UtilityClass;

@UtilityClass
class Texts {

    /** At most {@code max} code points, no NUL (Postgres refuses it) and no unpaired surrogate. */
    static boolean storable(String text, int max) {
        return text.codePointCount(0, text.length()) <= max
                && text.codePoints().noneMatch(c -> c == 0 || c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE);
    }
}
