package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.dto.CheckoutState;
import com.dotran.oms.core.domain.id.CustomerId;

import java.util.Optional;

public interface GetCheckoutUseCase {

    /** The customer's newest checkout, unless it was decided 30 days ago. */
    Optional<CheckoutState> newest(CustomerId customerId);
}
