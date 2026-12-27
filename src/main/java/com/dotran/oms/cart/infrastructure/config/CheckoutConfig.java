package com.dotran.oms.cart.infrastructure.config;

import com.dotran.oms.cart.application.service.CheckoutSwitch;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The switch of the checkout. It cannot be on without the two that end a checkout: a cart could then stay locked for ever. In an
 * emergency switch the checkout off first.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class CheckoutConfig {

    /** All three are read as the listeners and the job read theirs: anything but {@code true} is off. */
    @Bean
    CheckoutSwitch checkoutSwitch(@Value("${app.checkout.enabled}") String checkout, @Value("${app.checkout.replies.enabled}") String replies,
                                  @Value("${app.checkout.job.enabled}") String job) {
        boolean open = Boolean.parseBoolean(checkout);
        if (open && !(Boolean.parseBoolean(replies) && Boolean.parseBoolean(job))) {
            throw new IllegalStateException("CHECKOUT_ENABLED=true needs CHECKOUT_REPLIES_ENABLED=true and CHECKOUT_JOB_ENABLED=true: "
                    + "a checkout that was started must end");
        }
        log.info("New checkouts are {}", open ? "on" : "off");
        return new CheckoutSwitch(open);
    }
}
