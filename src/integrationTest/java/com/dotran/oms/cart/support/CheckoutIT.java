package com.dotran.oms.cart.support;

import com.dotran.oms.cart.support.CartClient.Answer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

/**
 * With new checkouts switched on. That needs the answers (so a real Kafka) and the job, whose first run comes after an hour: the tests
 * call its steps themselves.
 */
@TestPropertySource(properties = {"app.checkout.enabled=true", "app.checkout.job.enabled=true", "app.checkout.job.interval=PT1H"})
public abstract class CheckoutIT extends KafkaIT {

    protected static final String QUOTE = "5a1f0c1e-6f0a-4a53-8f5e-0c1d2e3f4a5b";
    /** As it is stored too. */
    protected static final String DELIVERY = "{\"address\":{\"line1\":\"12 Phố Hàng Bông\",\"ward\":\"Hoàn Kiếm\",\"city\":\"Hà Nội\","
            + "\"country\":\"VN\"},\"recipientName\":\"Nguyễn Thị \\\"Lan\\\" 🧊\",\"phone\":\"+84 912 345 678\"}";

    protected static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the page sends for the cart as it is now. */
    protected static ObjectNode orderOf(Answer page) {
        JsonNode cart = json(page.body());
        ObjectNode body = JSON.createObjectNode().put("cartId", cart.get("cartId").textValue()).put("version", cart.get("version").longValue())
                .put("pricesDigest", cart.get("pricesDigest").textValue());
        body.set("delivery", json(DELIVERY));
        ArrayNode quotes = body.putArray("quotes");
        cart.get("stores").forEach(store -> quotes.addObject().put("storeId", store.get("storeId").textValue()).put("quoteId", QUOTE));
        return body;
    }

    protected static UUID cartId(Answer page) {
        return UUID.fromString(page.get("cartId"));
    }

    protected int count(String what) {
        return jdbc.queryForObject("SELECT count(*) FROM " + what, Integer.class);
    }

    /** Everything stored, to show that a call wrote nothing. */
    protected String everything() {
        StringBuilder all = new StringBuilder();
        for (String table : new String[]{"carts", "cart_lines", "cart_checkouts", "cart_add_keys", "outbox_events", "sent"}) {
            all.append(jdbc.queryForObject("SELECT coalesce(string_agg(t::text, ';' ORDER BY t::text), '') FROM " + table + " t", String.class)).append('|');
        }
        return all.toString();
    }
}
