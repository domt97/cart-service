package com.dotran.oms.cart.application.service;

import com.dotran.oms.cart.application.client.OrderCheckoutsClient;
import com.dotran.oms.cart.application.client.OrderCheckoutsClient.Answer;
import com.dotran.oms.cart.application.client.OrderCheckoutsClient.State;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.Optional;
import java.util.function.BooleanSupplier;

@UseCase
@RequiredArgsConstructor
public class FollowUpCheckoutsService implements FollowUpCheckoutsUseCase {

    static final int MAX_BATCHES = 20;
    /** A command holds up to 100 lines. */
    static final int COMMANDS = 50;
    /** Token and answer together. No customer waits, but a row must end within the shutdown (application.yaml, await-termination-period). */
    static final Duration CALL = Duration.ofSeconds(5);

    private final CartTransactions transactions;
    private final CheckoutRepository checkouts;
    private final OrderCheckoutsClient orders;
    private final ApplyCheckoutOutcomeUseCase outcomes;

    @Override
    public int sendAgain(BooleanSupplier stop) {
        int sent = 0;
        for (int i = 0; i < MAX_BATCHES && !stop.getAsBoolean(); i++) {
            int commands = transactions.batch(() -> checkouts.sendDue(COMMANDS));
            sent += commands;
            if (commands < COMMANDS) {
                break;
            }
        }
        return sent;
    }

    @Override
    public Optional<CheckoutKey> nextToAsk() {
        return transactions.write(checkouts::takeNextToAsk);
    }

    /** Not in a transaction: no connection is held during the call. */
    @Override
    public Asked ask(CheckoutKey key) {
        Answer answer = orders.expire(key, CALL);
        return new Asked(answer, answer.state() == State.DECIDED ? outcomes.apply(key, answer.outcome()) : null);
    }
}
