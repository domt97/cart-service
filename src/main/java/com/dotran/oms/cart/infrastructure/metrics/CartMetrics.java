package com.dotran.oms.cart.infrastructure.metrics;

import com.dotran.oms.cart.application.usecase.ApplyCheckoutOutcomeUseCase;
import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase;
import com.dotran.oms.cart.domain.exception.Refusal;
import com.dotran.oms.core.rest.client.ServiceTokenFailureListener;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/** This service's counters, listed in CLAUDE.md. Never an id in a tag. */
@Component
@RequiredArgsConstructor
public class CartMetrics {

    /** Who closed an overdue cart. */
    public enum ClosedBy { CALL, JOB }

    /** How an outcome of order-service came. */
    public enum Via {
        /** Its message. */
        REPLY,
        /** The answer to our question. */
        ASKED
    }

    /** Why the facts of another service are not known. */
    public enum Unknown {
        /** No service token could be had. */
        NO_TOKEN,
        /** As many calls as allowed are running. */
        TOO_MANY_CALLS,
        NO_ANSWER_IN_TIME,
        NOT_REACHABLE,
        /** 401 or 403: a wrong client, audience or list of callers. Needs a person. */
        REFUSED,
        /** Any other status than 200. */
        FAILED,
        UNREADABLE_ANSWER,
        /** An asked store or item is missing in the answer, or says too little. */
        INCOMPLETE_ANSWER,
        INTERRUPTED
    }

    private final MeterRegistry registry;

    public void added() {
        registry.counter("cart.add", "result", "ADDED").increment();
    }

    public void addRefused(Refusal refusal) {
        registry.counter("cart.add", "result", refusal.name()).increment();
    }

    public void conflict(Refusal refusal) {
        registry.counter("cart.conflict", "reason", refusal.name()).increment();
    }

    public void busy() {
        registry.counter("cart.busy").increment();
    }

    public void closed(ClosedBy by, int carts) {
        registry.counter("cart.closed", "by", by.name()).increment(carts);
    }

    public void jobFailed(HousekeepingUseCase.Step step) {
        jobFailed(step.name());
    }

    public void jobFailed(FollowUpCheckoutsUseCase.Step step) {
        jobFailed(step.name());
    }

    private void jobFailed(String step) {
        registry.counter("cart.job.failures", "step", step).increment();
    }

    /** @param seconds read at every scrape; NaN when it is not known */
    public void oldestOverdue(Supplier<Number> seconds) {
        Gauge.builder("cart.overdue.oldest.seconds", seconds).register(registry);
    }

    /** @param seconds as above */
    public void oldestCheckout(Supplier<Number> seconds) {
        Gauge.builder("cart.checkout.oldest.seconds", seconds).register(registry);
    }

    public void checkoutAnswered(boolean repeated) {
        checkoutRequest(repeated ? "REPEATED" : "STARTED");
    }

    public void checkoutRefused(Refusal refusal) {
        checkoutRequest(refusal.name());
    }

    private void checkoutRequest(String result) {
        registry.counter("cart.checkout.requests", "result", result).increment();
    }

    public void checkoutOutcome(ApplyCheckoutOutcomeUseCase.Result result, Via via) {
        checkoutOutcome(result.name(), via);
    }

    public void contentMismatch(Via via) {
        checkoutOutcome("CONTENT_MISMATCH", via);
    }

    private void checkoutOutcome(String result, Via via) {
        registry.counter("cart.checkout.outcomes", "result", result, "via", via.name()).increment();
    }

    /** Reasons of a refusal: codes this version does not know (kept), and details that could not be read (left out). */
    public void unclearReasons(int unknownCodes, int droppedDetails) {
        registry.counter("cart.checkout.unknown.reasons", "what", "CODE").increment(unknownCodes);
        registry.counter("cart.checkout.unknown.reasons", "what", "DETAIL").increment(droppedDetails);
    }

    public void deadLetter(String topic) {
        registry.counter("cart.dead.letters", "topic", topic).increment();
    }

    public void factsUnknown(String source, Unknown reason) {
        registry.counter("cart.facts.unknown", "source", source, "reason", reason.name()).increment();
    }

    public void tokenFailed(ServiceTokenFailureListener.FailureReason reason) {
        registry.counter("cart.service.token.failures", "reason", reason.name()).increment();
    }
}
