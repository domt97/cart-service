package com.dotran.oms.cart.infrastructure.metrics;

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
        registry.counter("cart.job.failures", "step", step.name()).increment();
    }

    /** @param seconds read at every scrape; NaN when it is not known */
    public void oldestOverdue(Supplier<Number> seconds) {
        Gauge.builder("cart.overdue.oldest.seconds", seconds).register(registry);
    }

    public void factsUnknown(String source, Unknown reason) {
        registry.counter("cart.facts.unknown", "source", source, "reason", reason.name()).increment();
    }

    public void tokenFailed(ServiceTokenFailureListener.FailureReason reason) {
        registry.counter("cart.service.token.failures", "reason", reason.name()).increment();
    }
}
