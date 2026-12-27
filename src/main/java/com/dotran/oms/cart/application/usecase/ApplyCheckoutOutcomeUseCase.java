package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;

/** Ends the checkout of a cart with the outcome order-service gave it. Safe to repeat, by any instance and at the same time. */
public interface ApplyCheckoutOutcomeUseCase {

    enum Result {
        /** The cart is closed as ordered. */
        PLACED,
        /** The cart is open again. */
        REJECTED,
        /** This outcome was applied before; nothing changed. The normal answer to a copy. */
        DUPLICATE,
        /** Another outcome was applied before; nothing changed. order-service never gives two: orders may exist for an open cart. */
        CONTRADICTION,
        /** No such checkout: deleted after 30 days, another customer's, or never one of ours. */
        UNKNOWN
    }

    Result apply(CheckoutKey key, CheckoutOutcome outcome);
}
