package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.command.SetQuantityCmd;
import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.dto.ChangedLine;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.usecase.SetQuantityUseCase;
import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;


/** Sets the value, so of two devices the last one wins and a repeat changes nothing. */
@UseCase
@RequiredArgsConstructor
public class SetQuantityService implements SetQuantityUseCase {

    private final CartTransactions transactions;
    private final CartRepository carts;

    @Override
    public ChangedLine set(SetQuantityCmd cmd) {
        ExpectedUser.check(cmd.customerId(), cmd.expectedUser());
        // Thrown after the commit: an overdue cart stays closed.
        return transactions.write(() -> carts.lockLive(cmd.customerId())
                        .filter(cart -> cart.line(cmd.lineId()).isPresent())
                        .map(cart -> {
                            cart.setQuantity(cmd.lineId(), cmd.quantity()).ifPresent(change -> carts.save(cart, change));
                            return new ChangedLine(CartSummary.of(cart), cart.line(cmd.lineId()).orElseThrow());
                        }))
                .orElseThrow(() -> new CartRefusedException(Refusal.LINE_NOT_FOUND));
    }
}
