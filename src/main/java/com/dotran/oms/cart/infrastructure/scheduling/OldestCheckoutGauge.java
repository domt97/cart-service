package com.dotran.oms.cart.infrastructure.scheduling;

import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.infrastructure.logging.Redacted;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@code cart.checkout.oldest.seconds}: how long the oldest cart has been locked by a checkout. Like {@link OldestOverdueGauge}: read on
 * its own, NaN when it is not known.
 */
@Slf4j
@Component
public class OldestCheckoutGauge {

    private final CheckoutRepository checkouts;
    private volatile double seconds = Double.NaN;

    public OldestCheckoutGauge(CheckoutRepository checkouts, CartMetrics metrics) {
        this.checkouts = checkouts;
        metrics.oldestCheckout(() -> seconds);
    }

    @Scheduled(initialDelayString = "${app.housekeeping.gauge-interval}", fixedDelayString = "${app.housekeeping.gauge-interval}")
    public void read() {
        try {
            seconds = checkouts.oldestOpenSeconds();
        } catch (RuntimeException e) {
            seconds = Double.NaN;
            log.warn("The oldest open checkout cannot be read", Redacted.of(e));
        }
    }
}
