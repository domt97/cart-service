package com.dotran.oms.cart;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.KafkaIT;
import com.dotran.oms.cart.support.TestItem;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "logging.level.root=TRACE")
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Logs at TRACE while answers are read")
class ReplyLogSecrecyIT extends KafkaIT {

    private static final Duration SOON = Duration.ofSeconds(20);

    @Test
    @DisplayName("no SKU, order number or address, when it works, when it is tried again and on the way to the dead-letter topic")
    void nothingOfTheOrder(CapturedOutput output) {
        CartClient lan = customer();
        lan.add(OTHERS.sell(TestItem.of("ZQSKU"), "1000"), 2);
        CheckoutKey key = startCheckout(lan);
        UUID cartId = key.cartId().getValue();

        publish("CheckoutRejected", cartId, "\"{\\\"sku\\\":\\\"ZQBROKEN\\\",\"");
        ObjectNode badOrder = reply("CheckoutPlaced", lan.id, cartId, key.cartVersion());
        badOrder.putArray("orders").addObject().put("orderNumber", "ZQNUMBER").put("orderId", "ZQORDERID");
        publish("CheckoutPlaced", cartId, badOrder);
        await("dead letters", SOON, () -> deadLetters("CheckoutRejected", cartId).size() == 1 && deadLetters("CheckoutPlaced", cartId).size() == 1);

        ObjectNode rejected = reply("CheckoutRejected", lan.id, cartId, key.cartVersion());
        rejected.putArray("reasons").addObject().put("code", "INSUFFICIENT_STOCK").put("sku", "ZQSKU");
        jdbc.execute("ALTER TABLE cart_checkouts RENAME TO away");
        try {
            publish("CheckoutRejected", cartId, rejected);
            await("a failed attempt", SOON, () -> output.getAll().contains("failed (attempt 2)"));
        } finally {
            jdbc.execute("ALTER TABLE away RENAME TO cart_checkouts");
        }
        await("the outcome", SOON, () -> cartStatus(lan).equals("ACTIVE2"));

        assertThat(output).as("the capture works").contains("TRACE").contains("Sending CheckoutRejected record").contains("(42P01)")
                .contains("InvalidCheckoutOutcomeException: orders.orderId").contains("Checkout outcome REJECTED")
                .contains("requestId=flow-of-the-test");
        assertThat(output).as("Spring Kafka logs no failure itself: that would print the messages of all causes")
                .doesNotContain("Error handler threw an exception").doesNotContain("Seek to current after exception");
        for (String secret : new String[]{"ZQSKU", "ZQBROKEN", "ZQNUMBER", "ZQORDERID", "ZQPHONE", "ZQPRODUCT", "ZQSTORE"}) {
            assertThat(output.getAll().contains(secret)).as("%s in the log", secret).isFalse();
        }
    }
}
