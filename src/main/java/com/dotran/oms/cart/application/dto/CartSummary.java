package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;

/**
 * The short form of a cart.
 *
 * @param cartId    null without a live cart, as {@code version}
 * @param itemCount pieces
 * @param lineCount different items
 */
public record CartSummary(CustomerId customerId, CartId cartId, Long version, int itemCount, int lineCount) {

    public static CartSummary none(CustomerId customerId) {
        return new CartSummary(customerId, null, null, 0, 0);
    }

    public static CartSummary of(Cart cart) {
        return new CartSummary(cart.getCustomerId(), cart.getId(), cart.getVersion(),
                cart.getLines().stream().mapToInt(line -> line.quantity().value()).sum(), cart.getLines().size());
    }
}
