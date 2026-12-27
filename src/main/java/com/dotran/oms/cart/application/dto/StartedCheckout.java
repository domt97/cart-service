package com.dotran.oms.cart.application.dto;

/** @param repeated an earlier request had started it */
public record StartedCheckout(CheckoutState state, boolean repeated) {
}
