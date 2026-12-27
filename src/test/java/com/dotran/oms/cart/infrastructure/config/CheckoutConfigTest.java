package com.dotran.oms.cart.infrastructure.config;

import com.dotran.oms.cart.application.service.CheckoutSwitch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("The switch of the checkout")
class CheckoutConfigTest {

    /** The committed application.yaml with these variables. */
    private static ApplicationContextRunner with(String... variables) {
        return new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(CheckoutConfig.class).withPropertyValues(variables);
    }

    @Test
    @DisplayName("off unless it is switched on, also in localdev")
    void offByDefault() {
        with().run(context -> assertThat(context.getBean(CheckoutSwitch.class).open()).isFalse());
        with("spring.profiles.active=localdev").run(context -> assertThat(context.getBean(CheckoutSwitch.class).open()).isFalse());
        with("CHECKOUT_ENABLED=true").run(context -> assertThat(context.getBean(CheckoutSwitch.class).open()).isTrue());
        with("CHECKOUT_ENABLED=yes").run(context -> assertThat(context.getBean(CheckoutSwitch.class).open()).isFalse());
    }

    @ParameterizedTest
    @CsvSource({"CHECKOUT_REPLIES_ENABLED, false", "CHECKOUT_JOB_ENABLED, false", "CHECKOUT_REPLIES_ENABLED, yes", "CHECKOUT_JOB_ENABLED, yes",
            "CHECKOUT_JOB_ENABLED, 1"})
    @DisplayName("on without the answers or the job, which read only true as on: the service does not start and says why")
    void needsTheOthers(String variable, String value) {
        with("CHECKOUT_ENABLED=true", variable + "=" + value).run(context -> assertThat(context).getFailure()
                .rootCause().isInstanceOf(IllegalStateException.class).hasMessageContaining(variable + "=true"));
        with(variable + "=" + value).run(context -> assertThat(context).as("off: starts").hasNotFailed());
    }
}
