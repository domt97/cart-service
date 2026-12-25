package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.dto.CartSummary;
import com.dotran.oms.core.domain.id.CustomerId;

public interface GetCartSummaryUseCase {

    CartSummary get(CustomerId customerId);
}
