package com.dotran.oms.cart.application.repository;

import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.cart.application.dto.FoundCheckout;
import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.Delivery;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The checkouts of the carts. Lock order everywhere: the cart, then its checkout. A method that takes a key checks the customer
 * together with it, and only {@link #start}, {@link #closeOrdered} and {@link #reopen} change the cart: the last two when it is being
 * ordered in this very version.
 */
public interface CheckoutRepository {

    /**
     * The cart, locked by this transaction, is being ordered from now on: its checkout is stored and {@code PlaceCheckout} sent for the
     * first time.
     *
     * @param quotes the delivery quote of each store of the cart
     */
    void start(Cart cart, Delivery delivery, Map<StoreId, UUID> quotes);

    /** The cart was ordered: closed for ever. False when it is not being ordered in this version. */
    boolean closeOrdered(CheckoutKey key);

    /** Nothing was ordered: the cart can be changed again, in a new version, and its 7 days start again. False as above. */
    boolean reopen(CheckoutKey key);

    /** Stores the outcome of the open checkout and removes what was sent, which holds the address. False when it is not open. */
    boolean decide(CheckoutKey key, CheckoutOutcome outcome);

    Optional<StoredCheckout> find(CheckoutKey key);

    /** As its customer sees it. The delivery data are compared where they are stored; they never come back. */
    Optional<FoundCheckout> find(CheckoutKey key, Delivery delivery);

    /** The customer's newest checkout; nothing when that one was decided 30 days ago. */
    Optional<CheckoutState> newest(CustomerId customerId);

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
