package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.core.domain.id.CartId;

/**
 * A checkout as its customer sees it.
 *
 * @param outcome null while it is {@code PLACING}
 */
public record CheckoutState(CartId cartId, long version, StoredCheckout.Status status, CheckoutOutcome outcome) {
}
