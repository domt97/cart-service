package com.dotran.oms.cart.application.repository;

import com.dotran.oms.cart.application.command.AddLineCmd;

import java.util.Optional;

/** The keys of successful adds, kept 24 hours per customer. */
public interface AddKeyRepository {

    /** Whether the customer's key was used for the same add; empty when it was not used. */
    Optional<Boolean> usedForSameAdd(AddLineCmd cmd);

    /** Takes the key; false when it is taken. Waits for another transaction that is taking it. */
    boolean insertIfAbsent(AddLineCmd cmd);
}
