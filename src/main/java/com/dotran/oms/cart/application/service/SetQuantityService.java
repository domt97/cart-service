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


/**
 * Sets the quantity, and the note when the call has one, in one step. It sets values, so of two devices the last one wins and
 * a repeat changes nothing.
 */
@UseCase
@RequiredArgsConstructor
public class SetQuantityService implements SetQuantityUseCase {

    private final CartTransactions transactions;
    private final CartRepository carts;

    @Override
    public ChangedLine set(SetQuantityCmd cmd) {
        ExpectedUser.check(cmd.customerId(), cmd.expectedUser());
        // Without a live cart thrown after the commit: an overdue one stays closed. A live cart's own refusal has written nothing.
        return transactions.write(() -> carts.lockLive(cmd.customerId())
                        .map(cart -> {
                            cart.setQuantity(cmd.lineId(), cmd.quantity(), cmd.note()).ifPresent(change -> carts.save(cart, change));
                            return new ChangedLine(CartSummary.of(cart), cart.line(cmd.lineId()).orElseThrow());
                        }))
                .orElseThrow(() -> new CartRefusedException(Refusal.LINE_NOT_FOUND));
    }
}
