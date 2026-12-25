package com.dotran.oms.cart.infrastructure.rest.dto;

import java.util.UUID;

/** The short form and the line of the call; {@code line} is null when a repeated add finds it gone. */
public record ChangedLineResponse(UUID customerId, UUID cartId, Long version, int itemCount, int lineCount, Line line) {

    /** @param atMaximum the quantity is 99 */
    public record Line(UUID lineId, int quantity, boolean atMaximum) {
    }
}
