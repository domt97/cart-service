package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CartClient.Answer;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The committed default. */
@DisplayName("Checkouts switched off")
class CheckoutOffIT extends PostgresIT {

    @Test
    @DisplayName("a new one is refused without Retry-After and writes nothing; one that was started is still answered")
    void off() {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("TEA"), "1000");
        lan.add(tea, 1);
        Answer page = lan.page();
        String body = "{\"cartId\":\"" + page.get("cartId") + "\",\"version\":1,\"pricesDigest\":\"" + page.get("pricesDigest")
                + "\",\"delivery\":{\"address\":{\"line1\":\"1\",\"city\":\"H\",\"country\":\"VN\"},\"recipientName\":\"L\",\"phone\":\"9\"},"
                + "\"quotes\":[{\"storeId\":\"" + tea.storeId() + "\",\"quoteId\":\"" + UUID.randomUUID() + "\"}]}";
        Answer refused = lan.order(body);
        assertThat(refused.status()).isEqualTo(503);
        assertThat(refused.code()).isEqualTo("CHECKOUT_NOT_OPEN");
        assertThat(refused.retryAfter()).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_checkouts", Integer.class)).isZero();
        assertThat(lan.add(tea, 1).status()).as("the cart is open").isEqualTo(200);

        startCheckout(lan);
        String again = body.replace("\"version\":1", "\"version\":2");
        assertThat(lan.order(again).code()).isEqualTo("CHECKOUT_CONTENT_CHANGED");
        assertThat(lan.checkout().<String>get("status")).isEqualTo("PLACING");
        jdbc.update("UPDATE cart_checkouts SET status = 'REJECTED', content = NULL, next_action_at = NULL, checkout_id = cart_id, "
                + "reasons = '[]', decided_at = now()");
        assertThat(lan.order(again).<Boolean>get("repeated")).isTrue();
    }
}
