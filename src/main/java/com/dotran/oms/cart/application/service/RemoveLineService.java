package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.command.RemoveLineCmd;
import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.usecase.RemoveLineUseCase;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;

/** Removing a line that has gone changes nothing. */
@UseCase
@RequiredArgsConstructor
public class RemoveLineService implements RemoveLineUseCase {

    private final CartTransactions transactions;
    private final CartRepository carts;

    @Override
    public CartSummary remove(RemoveLineCmd cmd) {
        ExpectedUser.check(cmd.customerId(), cmd.expectedUser());
        return transactions.write(() -> carts.lockLive(cmd.customerId())
                .map(cart -> {
                    cart.remove(cmd.lineId()).ifPresent(change -> carts.save(cart, change));
                    return CartSummary.of(cart);
                })
                .orElseGet(() -> CartSummary.none(cmd.customerId())));
    }
}
