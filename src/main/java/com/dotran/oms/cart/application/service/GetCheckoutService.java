package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.GetCheckoutUseCase;
import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.CustomerId;
import lombok.RequiredArgsConstructor;

import java.util.Optional;

@UseCase
@RequiredArgsConstructor
public class GetCheckoutService implements GetCheckoutUseCase {

    private final CartTransactions transactions;
    private final CheckoutRepository checkouts;

    @Override
    public Optional<CheckoutState> newest(CustomerId customerId) {
        return transactions.read(() -> checkouts.newest(customerId));
    }
}
