package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.rest.client.ServiceTokenClient;
import com.dotran.oms.core.rest.client.ServiceTokenProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/** The calls to other services. A missing setting stops the start and is named; its value never is. */
@Configuration
public class ClientsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConfigurationProperties("app.clients.service-token")
    ServiceTokenProperties serviceTokenProperties() {
        return new ServiceTokenProperties();
    }

    @Bean
    ServiceTokenClient serviceTokenClient(ServiceTokenProperties properties, Clock clock, CartMetrics metrics) {
        return new ServiceTokenClient(properties, clock, metrics::tokenFailed);
    }

    @Bean
    @ConfigurationProperties("app.clients.stores")
    ServiceProperties storesProperties() {
        return new ServiceProperties();
    }

    @Bean
    @ConfigurationProperties("app.clients.inventory")
    ServiceProperties inventoryProperties() {
        return new ServiceProperties();
    }

    /** One object for both ports: the 16 places per service count for the add and the page together. */
    @Bean
    ServicesFacts servicesFacts(ServiceProperties storesProperties, ServiceProperties inventoryProperties,
                                ServiceTokenClient serviceToken, CartMetrics metrics) {
        return new ServicesFacts(serviceToken, calls("stores", storesProperties, serviceToken, metrics),
                calls("inventory", inventoryProperties, serviceToken, metrics));
    }

    @Bean
    @ConfigurationProperties("app.clients.order")
    ServiceProperties orderProperties() {
        return new ServiceProperties();
    }

    @Bean
    OrderCheckouts orderCheckouts(ServiceProperties orderProperties, ServiceTokenClient serviceToken, CartMetrics metrics) {
        return new OrderCheckouts(serviceToken, calls("order", orderProperties, serviceToken, metrics));
    }

    private static InternalCalls calls(String service, ServiceProperties properties, ServiceTokenClient serviceToken,
                                       CartMetrics metrics) {
        return new InternalCalls(service, properties.address("app.clients." + service + ".base-url"),
                properties.getConnectTimeout(), serviceToken, metrics);
    }
}
