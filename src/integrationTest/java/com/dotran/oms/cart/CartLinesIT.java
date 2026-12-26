package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CartClient.Answer;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The contract end to end: real requests, tokens, SQL and calls. */
@DisplayName("Changing the cart")
class CartLinesIT extends PostgresIT {

    private CartClient lan;
    private TestItem tea;
    private TestItem milk;

    @BeforeEach
    void sell() {
        lan = customer();
        tea = OTHERS.sell(TestItem.of("TEA"), "120000");
        milk = OTHERS.sell(tea.and("MILK, 1l {x}"), "30000.50");
    }

    private void age(String interval) {
        assertThat(jdbc.update("UPDATE carts SET last_activity_at = now() - ?::interval WHERE customer_id = ? "
                + "AND status = 'ACTIVE'", interval, lan.id)).isEqualTo(1);
    }

    private String tables() {
        return jdbc.queryForList("SELECT * FROM carts ORDER BY id") + "" + jdbc.queryForList("SELECT * FROM cart_lines ORDER BY id")
                + jdbc.queryForList("SELECT * FROM cart_add_keys ORDER BY idempotency_key");
    }

    private void refused(Answer answer, int status, String code) {
        assertThat(answer.status()).as(answer.body()).isEqualTo(status);
        assertThat(answer.code()).isEqualTo(code);
    }

    @Test
    @DisplayName("add, add again, set, remove, clear: the counts and the version after each")
    void lifecycle() {
        assertThat(lan.summary().counts()).isEqualTo("null/0/0");
        Answer first = lan.add(tea, 2);
        assertThat(first.status()).as(first.body()).isEqualTo(200);
        assertThat(first.counts()).isEqualTo("1/2/1");
        String line = first.get("line.lineId");
        Answer again = lan.add(tea, 98);
        assertThat(again.counts()).isEqualTo("2/99/1");
        assertThat(again.<String>get("line.lineId")).isEqualTo(line);
        assertThat(again.<Boolean>get("line.atMaximum")).isTrue();
        assertThat(lan.add(milk, 1).counts()).isEqualTo("3/100/2");
        assertThat(lan.set(line, 5).counts()).isEqualTo("4/6/2");
        assertThat(lan.set(line, 5).counts()).as("the same again").isEqualTo("4/6/2");
        assertThat(lan.summary().body()).isEqualTo(lan.remove(UUID.randomUUID().toString()).body());

        Map<String, Object> saved = jdbc.queryForMap("SELECT * FROM cart_lines WHERE sku = ?", milk.sku());
        assertThat(saved).containsEntry("store_name", "ZQSTORE").containsEntry("product_name", "ZQPRODUCT")
                .containsEntry("sku_name", "Large").containsEntry("price", new BigDecimal("30000.50"))
                .containsEntry("merchant_id", milk.merchantId()).containsEntry("product_id", milk.productId());

        String cart = first.get("cartId");
        assertThat(lan.remove(line).counts()).isEqualTo("5/1/1");
        assertThat(lan.remove(line).counts()).as("gone already").isEqualTo("5/1/1");
        refused(lan.set(line, 1), 404, "LINE_NOT_FOUND");
        refused(lan.clear(cart, 4), 409, "CART_CHANGED");
        assertThat(lan.clear(cart, 5).counts()).isEqualTo("6/0/0");
        assertThat(lan.clear(cart, 5).counts()).as("empty already").isEqualTo("6/0/0");
        assertThat(lan.add(tea, 1).<String>get("cartId")).as("an emptied cart is used on").isEqualTo(cart);
    }

    @Test
    @DisplayName("the same key again adds nothing, also while stores-service is down; with other content it is refused")
    void repeated() {
        UUID key = UUID.randomUUID();
        Answer first = lan.add(tea, 2, key);
        OTHERS.storesDown(true);
        String before = tables();
        assertThat(lan.add(tea, 2, key).body()).isEqualTo(first.body());
        refused(lan.add(tea, 3, key), 409, "IDEMPOTENCY_KEY_REUSED");
        refused(lan.add(milk, 2, key), 409, "IDEMPOTENCY_KEY_REUSED");
        assertThat(tables()).isEqualTo(before);
        assertThat(OTHERS.storeCalls).hasValue(1);

        lan.remove(first.get("line.lineId"));
        Answer gone = lan.add(tea, 2, key);
        assertThat(gone.counts()).isEqualTo("2/0/0");
        assertThat(gone.<Object>get("line")).isNull();
    }

    @Test
    @DisplayName("a refused add writes nothing and leaves its key free")
    void keyStaysFree() {
        UUID key = UUID.randomUUID();
        OTHERS.storesDown(true);
        Answer down = lan.add(tea, 2, key);
        refused(down, 503, "STORE_UNAVAILABLE");
        assertThat(down.retryAfter()).isEqualTo("1");
        OTHERS.storesDown(false);
        refused(lan.add(TestItem.of("NOBODY"), 1, key), 404, "ITEM_NOT_FOUND");
        refused(lan.add(new TestItem(tea.merchantId(), tea.storeId(), UUID.randomUUID(), "TEA"), 1, key), 404, "ITEM_NOT_FOUND");
        assertThat(tables()).isEqualTo("[][][]");
        assertThat(lan.add(tea, 2, key).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("store 11 and item 101 are refused by the cart as stored, and the key stays free")
    void full() {
        for (int s = 0; s < 10; s++) {
            TestItem item = OTHERS.sell(TestItem.of("S" + s), "1");
            assertThat(lan.add(item, 1).status()).isEqualTo(200);
        }
        UUID key = UUID.randomUUID();
        refused(lan.add(tea, 1, key), 409, "CART_STORES_FULL");
        jdbc.update("INSERT INTO cart_lines SELECT gen_random_uuid(), cart_id, merchant_id, store_id, product_id, 'X' || n, 1, "
                + "store_name, product_name, sku_name, thumbnail_url, price, currency, added_at, updated_at "
                + "FROM cart_lines, generate_series(1, 90) n WHERE sku = 'S0'");
        refused(lan.add(tea, 1, key), 409, "CART_FULL");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_add_keys WHERE idempotency_key = ?", Integer.class, key)).isZero();
        assertThat(lan.summary().counts()).isEqualTo("10/100/100");
    }

    @Test
    @DisplayName("a customer never reaches the cart, a line or a key of another one")
    void twoCustomers() {
        UUID key = UUID.randomUUID();
        Answer lans = lan.add(tea, 2, key);
        CartClient minh = customer();
        assertThat(minh.summary().counts()).isEqualTo("null/0/0");
        String before = tables();
        refused(minh.set(lans.get("line.lineId"), 9), 404, "LINE_NOT_FOUND");
        assertThat(minh.remove(lans.get("line.lineId")).counts()).isEqualTo("null/0/0");
        assertThat(minh.clear(lans.get("cartId"), 1).counts()).isEqualTo("null/0/0");
        assertThat(tables()).isEqualTo(before);

        assertThat(minh.add(tea, 1, key).counts()).as("a key counts per customer").isEqualTo("1/1/1");
        refused(minh.set(lans.get("line.lineId"), 9), 404, "LINE_NOT_FOUND");
        minh.remove(lans.get("line.lineId"));
        refused(minh.clear(lans.get("cartId"), 1), 409, "CART_CHANGED");
        assertThat(lan.summary().counts()).isEqualTo("1/2/1");
        assertThat(minh.summary().counts()).isEqualTo("1/1/1");
    }

    @Test
    @DisplayName("only a real change renews the 7 days")
    void activity() {
        UUID key = UUID.randomUUID();
        String line = lan.add(tea, 2, key).get("line.lineId");
        age("100 hours");
        String before = tables();
        lan.summary();
        lan.set(line, 2);
        lan.add(tea, 2, key);
        lan.remove(UUID.randomUUID().toString());
        assertThat(tables()).isEqualTo(before);
        lan.set(line, 3);
        assertThat(jdbc.queryForObject("SELECT now() - last_activity_at < interval '1 minute' FROM carts", Boolean.class)).isTrue();
    }

    @Test
    @DisplayName("a cart is live for 168 hours; after that every call treats it as closed, and it stays closed after a 404")
    void overdue() {
        Answer first = lan.add(tea, 2);
        String line = first.get("line.lineId");
        age("167 hours 59 minutes");
        assertThat(lan.summary().counts()).isEqualTo("1/2/1");

        age("168 hours");
        String before = tables();
        assertThat(lan.summary().counts()).isEqualTo("null/0/0");
        assertThat(tables()).as("the summary writes nothing").isEqualTo(before);
        refused(lan.set(line, 9), 404, "LINE_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT status || (closed_at = last_activity_at + interval '168 hours') FROM carts",
                String.class)).isEqualTo("ABANDONEDtrue");

        for (int call = 0; call < 3; call++) {
            Answer fresh = lan.add(tea, 1);
            assertThat(fresh.counts()).as("a new cart").isEqualTo("1/1/1");
            age("200 hours");
            Answer answer = switch (call) {
                case 0 -> lan.remove(fresh.get("line.lineId"));
                case 1 -> lan.clear(fresh.get("cartId"), 1);
                default -> lan.add(milk, 4);
            };
            assertThat(answer.status()).isEqualTo(200);
            assertThat(answer.counts()).isEqualTo(call == 2 ? "1/4/1" : "null/0/0");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM carts WHERE status = 'ABANDONED'", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_lines", Integer.class)).as("closed carts keep their lines").isEqualTo(5);
    }

    @Test
    @DisplayName("a note is stored and shown as typed, 100 emoji too; it stays with a new quantity and an add, and null removes it")
    void note() {
        String line = lan.add(tea, 2).get("line.lineId");
        lan.add(milk, 1);
        String emoji = "\uD83C\uDF75".repeat(100);
        assertThat(lan.set(line, 2, "\"" + emoji + "\"").counts()).isEqualTo("3/3/2");
        assertThat(lan.set(line, 3).counts()).isEqualTo("4/4/2");
        assertThat(lan.add(tea, 1).counts()).isEqualTo("5/5/2");
        Answer page = lan.page();
        assertThat(page.<String>get("stores[0].lines[0].note")).isEqualTo(emoji);
        assertThat(page.<Object>get("stores[0].lines[1].note")).isNull();
        refused(lan.set(line, 9, "\"" + "x".repeat(101) + "\""), 400, "VALIDATION_FAILED");
        assertThat(lan.set(line, 4, "null").counts()).isEqualTo("6/5/2");
        assertThat(lan.page().<Object>get("stores[0].lines[0].note")).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_lines WHERE note IS NOT NULL", Integer.class)).isZero();
    }

    @Test
    @DisplayName("while the cart is being ordered every change is 409 and writes nothing, also after 7 days; the repeat of an add is answered")
    void beingOrdered() {
        UUID key = UUID.randomUUID();
        Answer first = lan.add(tea, 2, key);
        String line = first.get("line.lineId");
        String cart = first.get("cartId");
        age("200 hours");
        startOrdering(lan);
        String before = tables();
        UUID fresh = UUID.randomUUID();
        refused(lan.add(milk, 1, fresh), 409, "CHECKOUT_IN_PROGRESS");
        refused(lan.add(tea, 1), 409, "CHECKOUT_IN_PROGRESS");
        refused(lan.set(line, 2), 409, "CHECKOUT_IN_PROGRESS");
        refused(lan.set(UUID.randomUUID().toString(), 2), 409, "CHECKOUT_IN_PROGRESS");
        refused(lan.remove(line), 409, "CHECKOUT_IN_PROGRESS");
        refused(lan.clear(cart, 1), 409, "CHECKOUT_IN_PROGRESS");
        refused(lan.add(TestItem.of("NOBODY"), 1), 404, "ITEM_NOT_FOUND");
        assertThat(lan.add(tea, 2, key).body()).isEqualTo(first.body());
        assertThat(lan.summary().counts()).isEqualTo("1/2/1");
        assertThat(tables()).isEqualTo(before);

        jdbc.update("UPDATE carts SET status = 'CHECKED_OUT', closed_at = now()");
        assertThat(lan.summary().counts()).isEqualTo("null/0/0");
        assertThat(lan.add(milk, 1, fresh).counts()).as("a new cart, and the refused key was free").isEqualTo("1/1/1");
    }

    @Test
    @DisplayName("an add saves the price of now, also for an item that is in the cart")
    void newPrice() {
        lan.add(tea, 99);
        OTHERS.sell(tea, "125000");
        assertThat(lan.add(tea, 1).counts()).isEqualTo("2/99/1");
        assertThat(jdbc.queryForObject("SELECT price FROM cart_lines", BigDecimal.class)).isEqualByComparingTo("125000");
    }
}
