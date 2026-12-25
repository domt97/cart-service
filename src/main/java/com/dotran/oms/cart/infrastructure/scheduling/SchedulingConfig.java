package com.dotran.oms.cart.infrastructure.scheduling;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Two threads ({@code spring.task.scheduling.pool.size}): a slow job never stops the gauge that would show it. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
