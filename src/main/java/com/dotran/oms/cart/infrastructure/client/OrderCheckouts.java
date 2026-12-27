package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.client.OrderCheckoutsClient;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomeReader;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomeReader.Read;
import com.dotran.oms.cart.infrastructure.checkout.InvalidCheckoutOutcomeException;
import com.dotran.oms.core.rest.client.ServiceTokenClient;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Reads the answer as strictly as the replies: an answer that is not clear must never open a cart. */
@RequiredArgsConstructor
class OrderCheckouts implements OrderCheckoutsClient {

    private final ServiceTokenClient serviceToken;
    private final InternalCalls orders;

    @Override
    public Answer expire(CheckoutKey key, Duration timeLeft) {
        long deadline = System.nanoTime() + timeLeft.toNanos();
        Optional<String> token = serviceToken.token(timeLeft);
        try (InternalCalls.Call<ExpireCheckoutMessage.Response> call = token.isEmpty() ? orders.withoutToken()
                : orders.start(ExpireCheckoutMessage.path(key),
                        new ExpireCheckoutMessage.Request(key.cartId().getValue(), key.cartVersion()),
                        ExpireCheckoutMessage.Response.class, token.get(), Duration.ofNanos(deadline - System.nanoTime()))) {
            return call.answer().map(this::read).orElse(Answer.NONE);
        }
    }

    private Answer read(ExpireCheckoutMessage.Response answer) {
        try {
            String status = CheckoutOutcomeReader.text(answer.status());
            return switch (status == null ? "" : status) {
                case "PENDING" -> Answer.PENDING;
                case "PLACED" -> decided(CheckoutOutcomeReader.placed(checkoutId(answer), answer.orders()));
                case "REJECTED", "STALE", "EXPIRED" -> {
                    if (CheckoutOutcomeReader.isNoOutcome(answer.checkoutId(), answer.reasons())) {
                        throw new InvalidCheckoutOutcomeException("reasons");
                    }
                    yield decided(CheckoutOutcomeReader.rejected(checkoutId(answer), answer.reasons()));
                }
                default -> throw new InvalidCheckoutOutcomeException("status");
            };
        } catch (InvalidCheckoutOutcomeException e) {
            orders.unreadable(e.getMessage());
            return Answer.NONE;
        }
    }

    private static Answer decided(Read read) {
        return Answer.decided(read.outcome(), read.dropped());
    }

    private static UUID checkoutId(ExpireCheckoutMessage.Response answer) {
        return CheckoutOutcomeReader.uuid(answer.checkoutId(), "checkoutId");
    }
}
