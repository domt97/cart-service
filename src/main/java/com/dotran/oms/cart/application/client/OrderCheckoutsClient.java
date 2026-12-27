package com.dotran.oms.cart.application.client;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;

import java.time.Duration;

/** Asks order-service itself how a checkout ended. */
public interface OrderCheckoutsClient {

    enum State {
        /** There is a final outcome. */
        DECIDED,
        /** order-service is still working on it: its outcome comes later. */
        PENDING,
        /** No usable answer. Says nothing about the checkout. */
        NO_ANSWER
    }

    /**
     * @param outcome only when {@code DECIDED}
     * @param dropped details of the outcome that could not be read and are left out
     */
    record Answer(State state, CheckoutOutcome outcome, int dropped) {

        public static final Answer PENDING = new Answer(State.PENDING, null, 0);
        public static final Answer NONE = new Answer(State.NO_ANSWER, null, 0);

        public static Answer decided(CheckoutOutcome outcome, int dropped) {
            return new Answer(State.DECIDED, outcome, dropped);
        }
    }

    /**
     * The outcome of this checkout. One that order-service has never heard of ends here for good: a command that arrives later finds it
     * expired. Safe to repeat. A call that fails is {@code NO_ANSWER}, never an exception.
     *
     * @param timeLeft for the service token and the call together
     */
    Answer expire(CheckoutKey key, Duration timeLeft);
}
