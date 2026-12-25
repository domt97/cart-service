package com.dotran.oms.cart.infrastructure.client;

import lombok.experimental.UtilityClass;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** Reading an answer that may lack anything. */
@UtilityClass
class Fields {

    /** The entry says whether it was found and, if so, all that a found one always has. */
    static boolean isComplete(Boolean found, Object... always) {
        return found != null && (!found || Stream.of(always).allMatch(Objects::nonNull));
    }

    static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
