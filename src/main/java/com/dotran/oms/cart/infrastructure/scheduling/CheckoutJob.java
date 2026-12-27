package com.dotran.oms.cart.infrastructure.scheduling;

import com.dotran.oms.cart.application.client.OrderCheckoutsClient.State;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase.Asked;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase.Step;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomes;
import com.dotran.oms.cart.infrastructure.logging.Redacted;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics.Via;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Follows up the checkouts that got no outcome. The steps are independent: asking is what ends a lock, so it runs also when sending
 * fails. Each run has its own requestId, which goes with its commands and calls. When the service shuts down, the running batch or
 * question is the last one.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.checkout.job.enabled", havingValue = "true")
public class CheckoutJob {

    /** No question starts later than this after the first one of a run; then new commands get their turn again. */
    static final Duration ASKING = Duration.ofSeconds(30);

    private final FollowUpCheckoutsUseCase checkouts;
    private final CheckoutOutcomes outcomes;
    private final CartMetrics metrics;
    private final Clock clock;
    private volatile boolean closing;

    @EventListener(ContextClosedEvent.class)
    public void close() {
        closing = true;
    }

    @Scheduled(initialDelayString = "${app.checkout.job.interval}", fixedDelayString = "${app.checkout.job.interval}")
    public void run() {
        try (MdcScope mdc = MdcScope.open()) {
            mdc.put(MdcKeys.REQUEST_ID, UUID.randomUUID());
            step(Step.SEND_AGAIN, this::sendAgain);
            step(Step.ASK, this::ask);
        }
    }

    private void step(Step step, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            metrics.jobFailed(step);
            log.error("Checkouts {} failed", step, Redacted.of(e));
        }
    }

    private void sendAgain() {
        int sent = checkouts.sendAgain(() -> closing);
        if (sent > 0) {
            log.info("Checkouts sent again: {}", sent);
        }
    }

    /** One at a time, and only until one gets no answer: while order-service is down each run tries one. */
    private void ask() {
        Instant end = clock.instant().plus(ASKING);
        while (!closing && clock.instant().isBefore(end)) {
            Optional<CheckoutKey> next = checkouts.nextToAsk();
            if (next.isEmpty() || !ask(next.get())) {
                return;
            }
        }
    }

    private boolean ask(CheckoutKey key) {
        log.info("Asking order-service about a checkout: cartId={} cartVersion={}", key.cartId().getValue(), key.cartVersion());
        Asked asked = checkouts.ask(key);
        if (asked.answer().state() == State.DECIDED) {
            outcomes.tell(key, asked.answer().outcome(), asked.answer().dropped(), asked.result(), Via.ASKED);
        } else {
            log.warn("Checkout still open: {} cartId={} cartVersion={}", asked.answer().state(), key.cartId().getValue(), key.cartVersion());
        }
        return asked.answer().state() != State.NO_ANSWER;
    }
}
