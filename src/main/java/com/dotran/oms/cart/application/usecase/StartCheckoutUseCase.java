package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.command.StartCheckoutCmd;
import com.dotran.oms.cart.application.dto.StartedCheckout;

public interface StartCheckoutUseCase {

    /**
     * Starts the checkout of a cart in the version the page shows, or answers the one that was started before for that version.
     *
     * @throws com.dotran.oms.cart.domain.exception.CartRefusedException nothing was ordered
     * @throws QuotesDoNotMatchException                                 the quotes are not for exactly the stores of the cart
     */
    StartedCheckout start(StartCheckoutCmd cmd);

    class QuotesDoNotMatchException extends RuntimeException {
    }
}
