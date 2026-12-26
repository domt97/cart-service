package com.dotran.oms.cart.application.repository;

import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.ClosedCart;
import com.dotran.oms.cart.application.dto.OpenCart;
import com.dotran.oms.cart.domain.model.Cart;
import com.dotran.oms.cart.domain.model.CartChange;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;

import java.util.Optional;

/** A cart without activity for 168 hours (BR-CRT-05) counts as closed in every method but {@link #findOpen}, by the database's clock. */
public interface CartRepository {

    CartSummary summary(CustomerId customerId);

    /** The live cart as committed now, in one statement; no lock. One that is being ordered is live. */
    Optional<Cart> findLive(CustomerId customerId);

    /** The cart that is not closed yet, overdue or not, with its lines, in one statement; no lock. */
    Optional<OpenCart> findOpen(CustomerId customerId);

    /** False when it is closed already, was used meanwhile, or is being ordered. */
    boolean closeIfOverdue(CartId cartId);

    /** The 7 days start again; the version stays. False when the cart is closed, overdue or being ordered. */
    boolean noteActivity(CartId cartId);

    /**
     * The customer's newest closed cart, when the 7 days closed it with items in it and less than 30 days ago; nothing when the
     * newest one was ordered.
     */
    Optional<ClosedCart> newestClosed(CustomerId customerId);

    /**
     * Locks the live cart, also one that is being ordered, until the end of the transaction and reads its lines. One that is
     * overdue is closed instead, so the caller must commit also when it answers a refusal.
     */
    Optional<Cart> lockLive(CustomerId customerId);

    /** Stores a new cart without lines, locked by this transaction; false when the customer has a live one, also one that is being ordered. */
    boolean insertIfNoneLive(Cart cart);

    /** Writes the change and the version of a cart this transaction has locked, and counts it as activity. */
    void save(Cart cart, CartChange change);
}
