package com.dotran.oms.cart.application.usecase;

import java.util.function.BooleanSupplier;

/** The regular work on all carts. Several instances may run it at once: they share the rows. */
public interface HousekeepingUseCase {

    enum Step {
        /** Carts without activity for 168 hours (BR-CRT-05). */
        CLOSE_OVERDUE_CARTS,
        /** Carts closed 30 days ago, with their lines. */
        DELETE_CLOSED_CARTS,
        /** The keys of adds, 24 hours old. */
        DELETE_ADD_KEYS,
        /** Checkouts decided 30 days ago whose cart lives on: a refused one goes on being used (BR-CRT-04). */
        DELETE_DECIDED_CHECKOUTS
    }

    /**
     * Works in small transactions and stops after a bounded number of them; the next run goes on.
     *
     * @param stop asked before each transaction
     * @return the rows done
     */
    int run(Step step, BooleanSupplier stop);
}
