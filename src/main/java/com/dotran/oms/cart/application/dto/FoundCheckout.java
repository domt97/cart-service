package com.dotran.oms.cart.application.dto;

/** @param otherDelivery it is open, and was started with other delivery data than the ones asked with */
public record FoundCheckout(CheckoutState state, boolean otherDelivery) {
}
