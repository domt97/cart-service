package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.CartPage;
import com.dotran.oms.cart.domain.model.CartStatus;

/**
 * @param status       null without a live cart
 * @param pricesDigest null without lines or without a current price for each
 * @param closedCart   null with a live cart, and when there is nothing to tell
 */
public record CartView(CartSummary summary, CartStatus status, CartPage page, String pricesDigest,
                       ClosedCart closedCart) {
}
