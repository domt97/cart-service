package com.dotran.oms.cart.support;

import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** The counters for a {@code @WebMvcTest}, which has no registry of its own. */
@TestConfiguration
public class TestMetrics {

    @Bean
    MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Bean
    CartMetrics cartMetrics(MeterRegistry registry) {
        return new CartMetrics(registry);
    }
}
