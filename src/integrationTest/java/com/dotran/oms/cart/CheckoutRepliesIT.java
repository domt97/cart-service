package com.dotran.oms.cart;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.KafkaIT;
import com.dotran.oms.cart.support.TestItem;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Answers of order-service through a real Kafka")
class CheckoutRepliesIT extends KafkaIT {

    private static final Duration SOON = Duration.ofSeconds(20);

    @Autowired
    private MeterRegistry registry;

    private CartClient lan;
    private CheckoutKey key;
    private UUID cartId;

    @BeforeEach
    void ordering() {
        lan = customer();
        lan.add(OTHERS.sell(TestItem.of("TEA"), "1000"), 2);
        key = startCheckout(lan);
        cartId = key.cartId().getValue();
    }

    private ObjectNode rejected() {
        ObjectNode reply = reply("CheckoutRejected", lan.id, cartId, key.cartVersion());
        reply.putArray("reasons").addObject().put("code", "STORE_CLOSED");
        return reply;
    }

    private void awaitStatus(String status) {
        await(status, SOON, () -> cartStatus(lan).equals(status));
    }

    @Test
    @DisplayName("a refusal opens the cart; its copy changes nothing")
    void refusal() {
        ObjectNode reply = rejected();
        double copies = registry.counter("cart.checkout.outcomes", "result", "DUPLICATE", "via", "REPLY").count();
        publish("CheckoutRejected", cartId, reply);
        publish("CheckoutRejected", cartId, reply);
        awaitStatus("ACTIVE2");
        await("the copy", SOON, () -> registry.counter("cart.checkout.outcomes", "result", "DUPLICATE", "via", "REPLY").count() == copies + 1);
        assertThat(cartStatus(lan)).isEqualTo("ACTIVE2");
        assertThat(lan.add(OTHERS.sell(TestItem.of("CAKE"), "1"), 1).counts()).isEqualTo("3/3/2");
    }

    @Test
    @DisplayName("orders close the cart")
    void placed() {
        ObjectNode reply = reply("CheckoutPlaced", lan.id, cartId, key.cartVersion());
        reply.putArray("orders").addObject().put("orderId", UUID.randomUUID().toString()).put("merchantId", UUID.randomUUID().toString())
                .put("storeId", UUID.randomUUID().toString()).put("orderNumber", "HN_Q1-261226-7");
        publish("CheckoutPlaced", cartId, reply);
        awaitStatus("CHECKED_OUT1");
    }

    @Test
    @DisplayName("records that can never work go to the dead-letter topic at once, named by the field, and the next one is handled")
    void deadLetter() {
        double before = registry.counter("cart.dead.letters", "topic", "CheckoutRejected").count();
        publish("CheckoutRejected", cartId, "\"{broken\"");
        publish("CheckoutRejected", cartId, rejected().put("cartVersion", 3.7));
        publish("CheckoutRejected", cartId, rejected());
        awaitStatus("ACTIVE2");
        assertThat(deadLetters("CheckoutRejected", cartId)).hasSize(2).last().satisfies(record ->
                assertThat(new String(record.headers().lastHeader("kafka_dlt-exception-cause-fqcn").value(), StandardCharsets.UTF_8))
                        .endsWith("InvalidCheckoutOutcomeException"));
        assertThat(registry.counter("cart.dead.letters", "topic", "CheckoutRejected").count()).isEqualTo(before + 2);
    }

    @Test
    @DisplayName("a database that does not answer for a while delays the outcome and loses nothing (how long: KafkaErrorHandlingConfigTest)")
    void databaseAway() throws Exception {
        freeze();
        try {
            publish("CheckoutRejected", cartId, rejected());
            Thread.sleep(12_000);
        } finally {
            unfreeze();
        }
        await("the outcome", Duration.ofSeconds(60), () -> {
            try {
                return cartStatus(lan).equals("ACTIVE2");
            } catch (DataAccessException e) {
                return false; // the first moment after the pause
            }
        });
        assertThat(deadLetters("CheckoutRejected", cartId)).isEmpty();
    }
}
