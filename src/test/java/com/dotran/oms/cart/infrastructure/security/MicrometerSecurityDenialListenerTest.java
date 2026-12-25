package com.dotran.oms.cart.infrastructure.security;

import com.dotran.oms.core.security.SecurityDenialListener.DenialReason;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerSecurityDenialListener")
class MicrometerSecurityDenialListenerTest {

    @Test
    @DisplayName("cart.security.denied{reason}: the reason is the only tag, never the path or method")
    void counts() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerSecurityDenialListener listener = new MicrometerSecurityDenialListener(registry);
        listener.denied(DenialReason.MISSING_TOKEN, "GET", "/v1/cart/me");
        listener.denied(DenialReason.MISSING_TOKEN, "POST", "/v1/cart/me");
        listener.denied(DenialReason.INVALID_TOKEN, "GET", "/v1/cart/me");

        assertThat(registry.get("cart.security.denied").tag("reason", "MISSING_TOKEN").counter().count()).isEqualTo(2);
        assertThat(registry.get("cart.security.denied").tag("reason", "INVALID_TOKEN").counter().count()).isEqualTo(1);
        for (Meter meter : registry.getMeters()) {
            assertThat(meter.getId().getTags()).extracting(t -> t.getKey()).containsExactly("reason");
        }
    }
}
