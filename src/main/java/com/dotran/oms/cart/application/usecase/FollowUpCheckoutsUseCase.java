package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.client.OrderCheckoutsClient.Answer;
import com.dotran.oms.cart.domain.model.CheckoutKey;

import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * No cart stays locked because a message was lost (ADR 0007): the command is sent again 1, 2 and 4 minutes after the first time, and from
 * 11 minutes on order-service is asked. Several instances may do this at once: they share the checkouts.
 */
public interface FollowUpCheckoutsUseCase {

    enum Step { SEND_AGAIN, ASK }

    /**
     * Sends every due command again, in small transactions and a bounded number of them; the next run goes on.
     *
     * @param stop asked before each transaction
     * @return the commands sent
     */
    int sendAgain(BooleanSupplier stop);

    /** Takes the checkout that waits longest to be asked for, and puts it back in the queue: whatever happens now, it comes again. */
    Optional<CheckoutKey> nextToAsk();

    /** Asks order-service and applies a final outcome. Without one nothing changes: time alone never opens a cart. */
    Asked ask(CheckoutKey key);

    /** @param result what became of the outcome; null without one */
    record Asked(Answer answer, ApplyCheckoutOutcomeUseCase.Result result) {
    }
}
