package com.dotran.oms.cart;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

/**
 * Cart service (ADR 0011): the server cart of a signed-in customer. Scans {@code com.dotran.oms} so the
 * oms-core beans (request id, MDC) load, except oms-core's {@code cloud} package (no AWS client is built) and its
 * exception handler (replaced by {@code CartExceptionHandler}).
 */
// UserDetailsServiceAutoConfiguration excluded: the token chains (SecurityConfig) do not make it back off, and it would
// create a generated in-memory user and log its password.
// The explicit @ComponentScan keeps Spring Boot's two default filters and adds the cloud exclusion.
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ComponentScan(basePackages = "com.dotran.oms", excludeFilters = {
        @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class),
        @ComponentScan.Filter(type = FilterType.CUSTOM, classes = AutoConfigurationExcludeFilter.class),
        @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.dotran\\.oms\\.core\\.cloud\\..*"),
        // replaced by CartExceptionHandler (a subclass): two advices would map the same exceptions
        @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.dotran\\.oms\\.core\\.rest\\.GlobalExceptionHandler")
})
public class CartServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(CartServiceApplication.class, args);
    }
}
