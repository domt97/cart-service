package com.dotran.oms.cart.infrastructure.rest.dto;

import java.util.UUID;

/** The short form; without a cart {@code cartId} and {@code version} are null and the counts 0. */
public record CartSummaryResponse(UUID customerId, UUID cartId, Long version, int itemCount, int lineCount) {
}
