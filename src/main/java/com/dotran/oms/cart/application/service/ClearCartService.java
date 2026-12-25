package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.command.ClearCartCmd;
import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.usecase.ClearCartUseCase;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;

/** Empties the cart the page shows; the cart itself stays. A cart that is empty or closed already is a success. */
@UseCase
@RequiredArgsConstructor
public class ClearCartService implements ClearCartUseCase {

    private final CartTransactions transactions;
    private final CartRepository carts;

    @Override
    public CartSummary clear(ClearCartCmd cmd) {
        ExpectedUser.check(cmd.customerId(), cmd.expectedUser());
        return transactions.write(() -> carts.lockLive(cmd.customerId())
                .map(cart -> {
                    cart.clear(cmd.cartId(), cmd.version()).ifPresent(change -> carts.save(cart, change));
                    return CartSummary.of(cart);
                })
                .orElseGet(() -> CartSummary.none(cmd.customerId())));
    }
}
