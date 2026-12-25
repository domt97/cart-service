package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.usecase.GetCartSummaryUseCase;
import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.CustomerId;
import lombok.RequiredArgsConstructor;

/** The number on the cart icon. Every page loads it, so it is no activity (BR-CRT-05) and writes nothing. */
@UseCase
@RequiredArgsConstructor
public class GetCartSummaryService implements GetCartSummaryUseCase {

    private final CartTransactions transactions;
    private final CartRepository carts;

    @Override
    public CartSummary get(CustomerId customerId) {
        return transactions.read(() -> carts.summary(customerId));
    }
}
