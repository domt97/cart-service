package com.dotran.oms.cart.application.repository;

import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;

import java.util.Optional;

/**
 * The checkouts of the carts. Lock order everywhere: the cart, then its checkout. A method that takes a key checks the customer
 * together with it, and only {@link #closeOrdered} and {@link #reopen} change the cart: when it is being ordered in this very version.
 */
public interface CheckoutRepository {

    /** The cart was ordered: closed for ever. False when it is not being ordered in this version. */
    boolean closeOrdered(CheckoutKey key);

    /** Nothing was ordered: the cart can be changed again, in a new version, and its 7 days start again. False as above. */
    boolean reopen(CheckoutKey key);

    /** Stores the outcome of the open checkout and removes what was sent, which holds the address. False when it is not open. */
    boolean decide(CheckoutKey key, CheckoutOutcome outcome);

    Optional<StoredCheckout> find(CheckoutKey key);

    /**
     * Sends {@code PlaceCheckout} for open checkouts that are due and younger than 11 minutes, unchanged since the first time, and sets
     * the next time.
     *
     * @return how many, at most {@code max}
     */
    int sendDue(int max);

    /** The open checkout of 11 minutes or more that is due longest; it is due again in 1 minute, or 5 when it is older than 15. */
    Optional<CheckoutKey> takeNextToAsk();

    /**
     * Age of the oldest open checkout, 0 without one. A cart that is being ordered without an open checkout counts from its last
     * activity: only a fault could make one, and nothing else would show it.
     */
    double oldestOpenSeconds();
}
