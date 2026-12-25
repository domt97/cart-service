package com.dotran.oms.cart.infrastructure.scheduling;

import com.dotran.oms.cart.application.repository.HousekeepingRepository;
import com.dotran.oms.cart.infrastructure.logging.Redacted;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@code cart.overdue.oldest.seconds}: how long the oldest overdue cart waits for the job. Read on its own, also with the job
 * switched off, so that a job that is stuck, failing or off shows. Not known (NaN) until the first read and after a failed one.
 */
@Slf4j
@Component
public class OldestOverdueGauge {

    private final HousekeepingRepository housekeeping;
    private volatile double seconds = Double.NaN;

    public OldestOverdueGauge(HousekeepingRepository housekeeping, CartMetrics metrics) {
        this.housekeeping = housekeeping;
        metrics.oldestOverdue(() -> seconds);
    }

    @Scheduled(initialDelayString = "${app.housekeeping.gauge-interval}", fixedDelayString = "${app.housekeeping.gauge-interval}")
    public void read() {
        try {
            seconds = housekeeping.oldestOverdueSeconds();
        } catch (RuntimeException e) {
            seconds = Double.NaN;
            log.warn("The oldest overdue cart cannot be read", Redacted.of(e));
        }
    }
}
