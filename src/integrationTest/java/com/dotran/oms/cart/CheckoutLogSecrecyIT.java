package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CheckoutIT;
import com.dotran.oms.cart.support.OtherServices;
import com.dotran.oms.cart.support.TestItem;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "logging.level.root=TRACE")
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Logs of an order at TRACE")
class CheckoutLogSecrecyIT extends CheckoutIT {

    private static final String[] FIELDS = {"line1", "line2", "ward", "district", "city", "postalCode"};
    /** Whole words: Kafka logs its random topic ids, and one can have a ZQ in it. */
    private static final String[] SECRETS = {"ZQline", "ZQward", "ZQdistrict", "ZQcity", "ZQpostal", "ZQNAME", "ZQPHONE", "ZQOTHER", "ZQNOTE", "ZQSKU",
            "ZQSTORE", "ZQPRODUCT", "ZQPHOTO", "ZQCART", "ZQDIGEST", "ZQNUMBER", "ZQZQ", "987654"};

    @Test
    @DisplayName("no name, phone, address, note, SKU, digest or token: started, repeated, refused, decided, and a failure while it is stored")
    void nothingOfTheOrder(CapturedOutput output) {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("ZQSKU"), "987654");
        String line = lan.add(tea, 2).get("line.lineId");
        lan.set(line, 2, "\"ZQNOTE\"");
        ObjectNode body = orderOf(lan.page());
        ObjectNode delivery = (ObjectNode) body.get("delivery");
        for (String field : FIELDS) {
            ((ObjectNode) delivery.get("address")).put(field, "ZQ" + field);
        }
        delivery.put("recipientName", "ZQNAME").put("phone", "ZQPHONE");

        ObjectNode invalid = body.deepCopy();
        for (String field : FIELDS) {
            ((ObjectNode) invalid.at("/delivery/address")).put(field, "ZQ".repeat(200));
        }
        ((ObjectNode) invalid.get("delivery")).put("phone", "ZQ\u0000");
        invalid.put("cartId", "ZQCART");
        assertThat(lan.order(invalid.toString()).status()).isEqualTo(400);
        assertThat(lan.order(body.toString().replace("\"ZQNAME\"", "{\"ZQNAME\":")).status()).isEqualTo(400);
        assertThat(lan.order(body.toString().replace("\"VN\"", "\"ZQ1\"")).status()).isEqualTo(400);
        assertThat(lan.order(body.deepCopy().put("version", 9).toString()).code()).isEqualTo("CART_CHANGED");
        assertThat(lan.order(body.deepCopy().put("pricesDigest", "ZQDIGEST").toString()).code()).isEqualTo("PRICES_CHANGED");
        ObjectNode quotes = body.deepCopy();
        quotes.withArray("quotes").addObject().put("storeId", UUID.randomUUID().toString()).put("quoteId", QUOTE);
        assertThat(lan.order(quotes.toString()).status()).isEqualTo(400);
        OTHERS.storesDown(true);
        assertThat(lan.order(body.toString()).code()).isEqualTo("PRICE_UNKNOWN");
        OTHERS.storesDown(false);
        OTHERS.stock(tea, 0);
        assertThat(lan.order(body.toString()).code()).isEqualTo("CHECKOUT_BLOCKED");
        OTHERS.stock(tea, 9);
        for (String table : new String[]{"cart_checkouts", "outbox_events"}) {
            jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT ck_test CHECK (false)");
            try {
                assertThat(lan.order(body.toString()).status()).isEqualTo(500);
            } finally {
                jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT ck_test");
            }
        }
        assertThat(lan.order(body.toString()).<Boolean>get("repeated")).isFalse();
        assertThat(lan.order(body.toString()).<Boolean>get("repeated")).isTrue();
        assertThat(lan.order(body.toString().replace("ZQPHONE", "ZQOTHER")).code()).isEqualTo("CHECKOUT_CONTENT_CHANGED");
        assertThat(lan.order(body.deepCopy().put("version", 9).toString()).code()).isEqualTo("CHECKOUT_IN_PROGRESS");
        for (String outcome : new String[]{"status = 'PLACED', orders = jsonb_build_array(jsonb_build_object('orderId', cart_id, 'merchantId', cart_id, "
                + "'storeId', cart_id, 'orderNumber', 'ZQNUMBER'))", "status = 'REJECTED', orders = NULL, "
                + "reasons = '[{\"code\":\"INSUFFICIENT_STOCK\",\"sku\":\"ZQSKU\"}]'"}) {
            jdbc.update("UPDATE cart_checkouts SET content = NULL, next_action_at = NULL, decided_at = now(), checkout_id = cart_id, " + outcome);
            for (CartClient.Answer answer : new CartClient.Answer[]{lan.order(body.toString()), lan.checkout()}) {
                assertThat(answer.body()).containsAnyOf("ZQNUMBER", "ZQSKU");
            }
        }

        assertThat(output).as("the capture works").contains("TRACE").contains("POST /v1/cart/me/checkout").contains("23514")
                .contains("Outbox message queued: eventType=PlaceCheckout").contains("Refused: PRICES_CHANGED");
        List<String> secrets = new ArrayList<>(List.of(SECRETS));
        secrets.addAll(List.of(body.get("pricesDigest").textValue(), lan.token, OtherServices.SERVICE_TOKEN));
        for (String secret : secrets) {
            assertThat(output.getAll().contains(secret)).as("%.12s in the log", secret).isFalse();
        }
    }
}
