package com.dotran.oms.cart.infrastructure.scheduling;

import com.dotran.oms.cart.application.usecase.HousekeepingUseCase;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase.Step;
import com.dotran.oms.cart.infrastructure.logging.Redacted;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs every step; one that fails is counted and never stops the next. The next run repeats what is left. When the service
 * shuts down, the running batch is the last one.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty("app.housekeeping.enabled")
public class HousekeepingJob {

    private final HousekeepingUseCase housekeeping;
    private final CartMetrics metrics;
    private volatile boolean closing;

    @EventListener(ContextClosedEvent.class)
    public void close() {
        closing = true;
    }

    @Scheduled(initialDelayString = "${app.housekeeping.interval}", fixedDelayString = "${app.housekeeping.interval}")
    public void run() {
        for (Step step : Step.values()) {
            try {
                int rows = housekeeping.run(step, () -> closing);
                if (rows > 0) {
                    log.info("Housekeeping {}: {} rows", step, rows);
                }
            } catch (RuntimeException e) {
                metrics.jobFailed(step);
                log.error("Housekeeping {} failed", step, Redacted.of(e));
            }
        }
    }
}
