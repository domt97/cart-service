package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.dto.CartView;
import com.dotran.oms.core.domain.id.CustomerId;

public interface GetCartUseCase {

    CartView get(CustomerId customerId);
}
