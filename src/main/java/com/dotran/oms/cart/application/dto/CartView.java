package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.CartPage;

/** @param closedCart null with a live cart, and when there is nothing to tell */
public record CartView(CartSummary summary, CartPage page, ClosedCart closedCart) {
}
