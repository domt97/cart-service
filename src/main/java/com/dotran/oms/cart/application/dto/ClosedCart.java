package com.dotran.oms.cart.application.dto;

import com.dotran.oms.core.domain.id.CartId;

import java.time.Instant;

/** A cart that was closed after 7 days without activity (BR-CRT-05). @param itemCount pieces */
public record ClosedCart(CartId cartId, Instant closedAt, int itemCount) {
}
