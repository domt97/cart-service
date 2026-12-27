package com.dotran.oms.cart.application.repository;

import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;

import java.util.Optional;

/**
 * The checkouts of the carts. Lock order everywhere: the cart, then its checkout. Every method checks the customer together with
 * the key, and only {@link #closeOrdered} and {@link #reopen} touch the cart: when it is being ordered in this very version.
 */
public interface CheckoutRepository {

    /** The cart was ordered: closed for ever. False when it is not being ordered in this version. */
    boolean closeOrdered(CheckoutKey key);

    /** Nothing was ordered: the cart can be changed again, in a new version, and its 7 days start again. False as above. */
    boolean reopen(CheckoutKey key);

    /** Stores the outcome of the open checkout and removes what was sent, which holds the address. False when it is not open. */
    boolean decide(CheckoutKey key, CheckoutOutcome outcome);

    Optional<StoredCheckout> find(CheckoutKey key);
}
