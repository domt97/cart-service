package com.dotran.oms.cart.application.service;

/** @param open new checkouts may start; one that was started goes on, and is answered, either way */
public record CheckoutSwitch(boolean open) {
}
