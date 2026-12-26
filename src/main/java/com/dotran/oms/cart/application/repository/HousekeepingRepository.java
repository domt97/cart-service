package com.dotran.oms.cart.application.repository;

/** Each method is one statement on at most {@code max} rows, oldest first; rows another transaction holds are passed over. */
public interface HousekeepingRepository {

    int closeOverdueCarts(int max);

    int deleteClosedCarts(int max);

    int deleteAddKeys(int max);

    int deleteDecidedCheckouts(int max);

    /** How long the oldest overdue cart has been waiting to be closed; 0 when none is. */
    double oldestOverdueSeconds();
}
