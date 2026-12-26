package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.repository.HousekeepingRepository;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;

import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;

@UseCase
@RequiredArgsConstructor
public class HousekeepingService implements HousekeepingUseCase {

    static final int MAX_BATCHES = 20;
    static final int ROWS = 500;
    /** A cart takes up to 100 lines with it. */
    static final int CARTS_TO_DELETE = 100;

    private final CartTransactions transactions;
    private final HousekeepingRepository housekeeping;

    @Override
    public int run(Step step, BooleanSupplier stop) {
        return switch (step) {
            case CLOSE_OVERDUE_CARTS -> batches(ROWS, housekeeping::closeOverdueCarts, stop);
            case DELETE_CLOSED_CARTS -> batches(CARTS_TO_DELETE, housekeeping::deleteClosedCarts, stop);
            case DELETE_ADD_KEYS -> batches(ROWS, housekeeping::deleteAddKeys, stop);
            case DELETE_DECIDED_CHECKOUTS -> batches(ROWS, housekeeping::deleteDecidedCheckouts, stop);
        };
    }

    private int batches(int size, IntUnaryOperator batch, BooleanSupplier stop) {
        int done = 0;
        for (int i = 0; i < MAX_BATCHES && !stop.getAsBoolean(); i++) {
            int rows = transactions.batch(() -> batch.applyAsInt(size));
            done += rows;
            if (rows < size) {
                break;
            }
        }
        return done;
    }
}
