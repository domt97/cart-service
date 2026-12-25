package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.CartLine;

/** The cart after a call on one line, and that line; null when a repeated add finds it gone. */
public record ChangedLine(CartSummary cart, CartLine line) {
}
