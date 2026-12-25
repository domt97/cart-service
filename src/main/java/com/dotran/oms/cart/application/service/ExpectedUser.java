package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.domain.exception.CartRefusedException;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.core.domain.id.CustomerId;
import lombok.experimental.UtilityClass;

/** Every write first: a page of one user never changes the cart of another who signed in meanwhile. */
@UtilityClass
class ExpectedUser {

    static void check(CustomerId customerId, CustomerId expectedUser) {
        if (!customerId.equals(expectedUser)) {
            throw new CartRefusedException(Refusal.SIGNED_IN_USER_CHANGED);
        }
    }
}
