package com.dotran.oms.cart.domain.model;

import java.util.UUID;

/** What one call did to the lines of a cart, for the repository. Without a change there is none, and nothing is written. */
public sealed interface CartChange {

    record LineAdded(CartLine line) implements CartChange {
    }

    record LineUpdated(CartLine line) implements CartChange {
    }

    record LineRemoved(UUID lineId) implements CartChange {
    }

    record AllLinesRemoved() implements CartChange {
    }
}
