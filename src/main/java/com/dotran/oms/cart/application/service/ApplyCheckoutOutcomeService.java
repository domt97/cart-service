package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;

/**
 * The cart's own row decides who is first: its update asks for {@code CHECKING_OUT} in this version, so of two outcomes, copies
 * or not, only one finds it.
 */
@UseCase
@RequiredArgsConstructor
public class ApplyCheckoutOutcomeService implements ApplyCheckoutOutcomeUseCase {

    private final CartTransactions transactions;
    private final CheckoutRepository checkouts;

    @Override
    public Result apply(CheckoutKey key, CheckoutOutcome outcome) {
        return transactions.write(() -> {
            boolean placed = outcome instanceof CheckoutOutcome.Placed;
            boolean unlocked = placed ? checkouts.closeOrdered(key) : checkouts.reopen(key);
            if (!unlocked) {
                return checkouts.find(key).map(stored -> compare(stored, placed, outcome)).orElse(Result.UNKNOWN);
            }
            if (!checkouts.decide(key, outcome)) {
                throw new IllegalStateException("The cart is being ordered, but has no open checkout");
            }
            return placed ? Result.PLACED : Result.REJECTED;
        });
    }

    private static Result compare(StoredCheckout stored, boolean placed, CheckoutOutcome outcome) {
        if (stored.status() == StoredCheckout.Status.PLACING) {
            throw new IllegalStateException("The checkout is open, but its cart is not being ordered");
        }
        boolean same = (stored.status() == StoredCheckout.Status.PLACED) == placed
                && outcome.checkoutId().equals(stored.checkoutId());
        return same ? Result.DUPLICATE : Result.CONTRADICTION;
    }
}
