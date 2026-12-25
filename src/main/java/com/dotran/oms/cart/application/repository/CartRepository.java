package com.dotran.oms.cart.application.repository;

import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartChange;
import com.dotran.oms.core.domain.id.CustomerId;

import java.util.Optional;

/** A cart without activity for 168 hours (BR-CRT-05) counts as closed in every method, by the database's clock. */
public interface CartRepository {

    CartSummary summary(CustomerId customerId);

    /** The live cart as committed now, in one statement; no lock. */
    Optional<Cart> findLive(CustomerId customerId);

    /**
     * Locks the live cart until the end of the transaction and reads its lines. One that is overdue is closed instead, so
     * the caller must commit also when it answers a refusal.
     */
    Optional<Cart> lockLive(CustomerId customerId);

    /** Stores a new cart without lines, locked by this transaction; false when the customer has a live one. */
    boolean insertIfNoneLive(Cart cart);

    /** Writes the change and the version of a cart this transaction has locked, and counts it as activity. */
    void save(Cart cart, CartChange change);
}
