package com.dotran.oms.cart.infrastructure.scheduling;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Three threads ({@code spring.task.scheduling.pool.size}): a slow job stops neither the other one nor the gauges that would show it. */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {

    /** Read as {@link CheckoutJob} reads it: anything but {@code true} is off, and must show. */
    SchedulingConfig(@Value("${app.checkout.job.enabled}") String checkoutJob) {
        if (!Boolean.parseBoolean(checkoutJob)) {
            log.warn("CHECKOUT_JOB_ENABLED is not true: a cart whose checkout gets no answer stays locked");
        }
    }
}
