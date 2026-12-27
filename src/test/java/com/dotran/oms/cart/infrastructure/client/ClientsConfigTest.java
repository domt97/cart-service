package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.client.CartFactsClient;
import com.dotran.oms.cart.application.client.OrderCheckoutsClient;
import com.dotran.oms.cart.application.client.StoreFactsClient;
import com.dotran.oms.cart.support.TestMetrics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** With the committed application.yaml. */
@DisplayName("Settings of the calls to other services")
class ClientsConfigTest {

    private static final String[] ALL = {"STORES_SERVICE_URL=http://stores:8048", "CART_SERVICE_CLIENT_SECRET=ZQSECRET",
            "OMS_SERVICE_TOKEN_URI=http://idp/token",
            "INVENTORY_SERVICE_URL=http://inventory:8058", "ORDER_SERVICE_URL=http://order:8068"};

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(ClientsConfig.class, TestMetrics.class);

    @Test
    @DisplayName("each missing setting stops the start and is named, without a value")
    void missing() {
        String[] names = {"app.clients.stores.base-url", "app.clients.service-token.client-secret",
                "app.clients.service-token.uri", "app.clients.inventory.base-url", "app.clients.order.base-url"};
        for (int i = 0; i < ALL.length; i++) {
            String[] others = ALL.clone();
            others[i] = "UNUSED=1";
            String name = names[i];
            runner.withPropertyValues(others).run(context -> assertThat(context).getFailure().rootCause()
                    .hasMessageStartingWith(name).hasMessageNotContaining("ZQ"));
        }
        for (String wrong : new String[]{"ftp://stores", "http://stores/api"}) {
            runner.withPropertyValues(ALL).withPropertyValues("STORES_SERVICE_URL=" + wrong)
                    .run(context -> assertThat(context).getFailure().rootCause().hasMessageStartingWith(names[0]));
        }
    }

    @Test
    @DisplayName("starts with the five settings, and in localdev without any")
    void complete() {
        runner.withPropertyValues(ALL).run(context -> assertThat(context).hasSingleBean(StoreFactsClient.class)
                .hasSingleBean(CartFactsClient.class).hasSingleBean(OrderCheckoutsClient.class));
        runner.withPropertyValues("spring.profiles.active=localdev")
                .run(context -> assertThat(context).hasSingleBean(StoreFactsClient.class));
    }
}
