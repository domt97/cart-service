package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.Cart;

/**
 * A cart that is not closed yet, and what its last activity means now, by the database's clock. Neither is true while an order
 * is being placed from it: the 7 days do not count then.
 *
 * @param overdue 168 hours or more without activity: it counts as closed (BR-CRT-05)
 * @param stale   an hour or more: opening the page is noted
 */
public record OpenCart(Cart cart, boolean overdue, boolean stale) {
}
