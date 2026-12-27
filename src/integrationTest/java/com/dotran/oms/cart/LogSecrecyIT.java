package com.dotran.oms.cart;

import com.dotran.oms.cart.application.usecase.FollowUpCheckoutsUseCase;
import com.dotran.oms.cart.infrastructure.checkout.CheckoutOutcomes;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.scheduling.CheckoutJob;
import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.OtherServices;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

import java.time.Clock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "logging.level.root=TRACE")
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Logs at TRACE")
class LogSecrecyIT extends PostgresIT {

    @Autowired
    private FollowUpCheckoutsUseCase followUp;
    @Autowired
    private CheckoutOutcomes outcomes;
    @Autowired
    private CartMetrics metrics;

    @Test
    @DisplayName("no address, SKU, order number or token when a checkout is sent again and asked for, also when that fails")
    void nothingOfTheCheckout(CapturedOutput output) {
        CartClient lan = customer();
        lan.add(OTHERS.sell(TestItem.of("ZQSKU"), "1000"), 2);
        startCheckout(lan);
        CheckoutJob job = new CheckoutJob(followUp, outcomes, metrics, Clock.systemUTC());
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT ck_test CHECK (false)");
        try {
            jdbc.update("UPDATE cart_checkouts SET requested_at = now() - interval '2 minutes', next_action_at = now()");
            job.run();
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT ck_test");
        }
        job.run();
        for (String answer : new String[]{"{\"status\":\"ZQSTATUS\"}", "{\"status\":\"PLACED\",\"checkoutId\":\"" + UUID.randomUUID()
                + "\",\"orders\":[{\"orderNumber\":\"ZQNUMBER\"}]}", "{\"status\":\"REJECTED\",\"checkoutId\":\"" + UUID.randomUUID()
                + "\",\"reasons\":[{\"code\":\"INSUFFICIENT_STOCK\",\"sku\":\"ZQSKU\"}]}"}) {
            OTHERS.orderAnswers(key -> json(answer));
            jdbc.update("UPDATE cart_checkouts SET requested_at = now() - interval '20 minutes', next_action_at = now()");
            job.run();
        }

        assertThat(output).as("the capture works").contains("TRACE").contains("Checkouts SEND_AGAIN failed").contains("23514")
                .contains("Outbox message queued: eventType=PlaceCheckout").contains("is wrong in: status")
                .contains("is wrong in: orders.orderId").contains("Checkout outcome REJECTED");
        for (String secret : new String[]{"ZQ", lan.token, OtherServices.SERVICE_TOKEN}) {
            assertThat(output.getAll().contains(secret)).as("%.12s in the log", secret).isFalse();
        }
    }

    private static JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("no SKU, product, photo, note, store name, key, token or secret, in good and in bad calls")
    void nothingOfTheCart(CapturedOutput output) {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("ZQSKU"), "987654");
        UUID key = UUID.randomUUID();
        String line = lan.add(tea, 2, key).get("line.lineId");
        lan.add(tea, 3, key);
        lan.set(line, 5);
        assertThat(lan.set(line, 5, "\"ZQNOTE\"").status()).isEqualTo(200);
        assertThat(lan.set(line, 5, "\"ZQ" + "x".repeat(99) + "\"").status()).isEqualTo(400);
        assertThat(lan.page().body()).contains("ZQPRODUCT", "987654", "ZQNOTE");
        lan.add(TestItem.of("ZQGONE"), 1);
        lan.add(new TestItem(tea.merchantId(), tea.storeId(), tea.productId(), "ZQ\\u0000"), 1);
        lan.add(new TestItem(tea.merchantId(), tea.storeId(), tea.productId(), "ZQ\"BROKEN"), 1);
        OTHERS.storesDown(true);
        OTHERS.inventoryDown(true);
        lan.page();
        lan.add(tea, 1);
        jdbc.execute("ALTER TABLE cart_lines ADD CONSTRAINT ck_test CHECK (quantity <> 77)");
        try {
            assertThat(lan.set(line, 77).status()).isEqualTo(500);
        } finally {
            jdbc.execute("ALTER TABLE cart_lines DROP CONSTRAINT ck_test");
        }

        assertThat(output).as("the capture works").contains("POST /v1/cart/me/lines").contains("GET /v1/cart/me ").contains("23514").contains("TRACE");
        for (String secret : new String[]{"ZQ", "987654", key.toString(), lan.token, OtherServices.SERVICE_TOKEN}) {
            assertThat(output.getAll().contains(secret)).as("%.12s in the log", secret).isFalse();
        }
    }
}
