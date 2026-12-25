package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.client.StoreFactsClient;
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
    StoreFactsClient storeFactsClient(ServiceProperties storesProperties, ServiceTokenClient serviceToken, CartMetrics metrics) {
        return new StoresCartItemsClient(new InternalCalls("stores", storesProperties.address("app.clients.stores.base-url"),
                storesProperties.getConnectTimeout(), serviceToken, metrics));
    }
}
