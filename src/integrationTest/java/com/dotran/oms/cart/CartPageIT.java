package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CartClient.Answer;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("The cart page")
class CartPageIT extends PostgresIT {

    private CartClient lan;
    private TestItem tea;

    @BeforeEach
    void sell() {
        lan = customer();
        tea = OTHERS.sell(TestItem.of("TEA"), "120000");
    }

    private void age(String interval) {
        assertThat(jdbc.update("UPDATE carts SET last_activity_at = now() - ?::interval WHERE customer_id = ? "
                + "AND status = 'ACTIVE'", interval, lan.id)).isEqualTo(1);
    }

    private String carts() {
        return jdbc.queryForList("SELECT * FROM carts ORDER BY id").toString();
    }

    @Test
    @DisplayName("current prices and stock by store, in the order of adding; both services are asked once for the whole cart")
    void page() {
        TestItem toy = OTHERS.sell(TestItem.of("TOY, 1 {x}"), "10.50");
        TestItem milk = OTHERS.sell(tea.and("MILK"), "30000");
        lan.add(tea, 2);
        lan.add(toy, 1);
        lan.add(milk, 4);
        OTHERS.sell(tea, "125000");
        OTHERS.stock(milk, 3);
        OTHERS.storeCalls.set(0);
        Answer page = lan.page();
        assertThat(page.status()).as(page.body()).isEqualTo(200);
        assertThat(page.counts()).isEqualTo("3/7/3");
        assertThat(page.<List<String>>get("stores[*].storeId")).containsExactly(tea.storeId().toString(), toy.storeId().toString());
        assertThat(page.<List<String>>get("stores[*].lines[*].sku")).containsExactly("TEA", "MILK", toy.sku());
        assertThat(page.<List<List<String>>>get("stores[*].lines[*].flags").toString())
                .isEqualTo("[[\"PRICE_CHANGED\"],[\"INSUFFICIENT_STOCK\"],[]]");
        assertThat(page.<Object>get("stores[0].lines[0].price")).isEqualTo(125000);
        assertThat(page.<Object>get("stores[0].lines[0].priceWhenAdded")).isEqualTo(120000);
        assertThat(page.<Object>get("stores[0].lines[1].availableQuantity")).isEqualTo(3);
        assertThat(page.<Object>get("stores[0].subtotal")).isEqualTo(370000);
        assertThat(page.<Object>get("stores[1].lines[0].lineTotal")).as("whole dong").isEqualTo(11);
        assertThat(page.<Object>get("total")).isEqualTo(370011);
        assertThat(page.<Boolean>get("checkoutBlocked")).isTrue();
        assertThat(OTHERS.storeCalls).hasValue(1);
        assertThat(OTHERS.stockCalls).hasValue(1);
    }

    @Test
    @DisplayName("a service that is down: the page is answered with what is saved, marked unknown, not blocked")
    void servicesDown() {
        lan.add(tea, 2);
        OTHERS.inventoryDown(true);
        assertThat(lan.page().<List<String>>get("stores[0].lines[0].flags")).containsExactly("STOCK_UNKNOWN");
        OTHERS.storesDown(true);
        Answer page = lan.page();
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.<List<String>>get("stores[0].flags")).containsExactly("STORE_UNKNOWN");
        assertThat(page.<List<String>>get("stores[0].lines[0].flags")).containsExactlyInAnyOrder("PRICE_UNKNOWN", "STOCK_UNKNOWN");
        assertThat(page.<String>get("stores[0].storeName")).isEqualTo("ZQSTORE");
        assertThat(page.<Object>get("total")).isEqualTo(240000);
        assertThat(page.<Boolean>get("checkoutBlocked")).isFalse();
    }

    @Test
    @DisplayName("no cart, or an empty one: nothing is created and nobody is asked; another customer sees nothing of it")
    void nothing() {
        assertThat(lan.page().counts()).isEqualTo("null/0/0");
        assertThat(carts()).isEqualTo("[]");
        Answer added = lan.add(tea, 2);
        assertThat(customer().page().body()).doesNotContain(added.<String>get("cartId")).contains("\"stores\":[]");
        lan.remove(added.get("line.lineId"));
        OTHERS.storeCalls.set(0);
        assertThat(lan.page().counts()).isEqualTo("2/0/0");
        assertThat(OTHERS.storeCalls.get() + OTHERS.stockCalls.get()).isZero();
    }

    @Test
    @DisplayName("opening the page renews the 7 days, noted once an hour; the version stays")
    void activity() {
        lan.add(tea, 2);
        age("59 minutes");
        String before = carts();
        lan.page();
        assertThat(carts()).isEqualTo(before);
        for (String age : List.of("61 minutes", "167 hours 59 minutes")) {
            age(age);
            assertThat(lan.page().counts()).isEqualTo("1/2/1");
            assertThat(jdbc.queryForObject("SELECT now() - last_activity_at < interval '1 minute' FROM carts", Boolean.class))
                    .isTrue();
        }
    }

    @Test
    @DisplayName("after 168 hours the page closes the cart and tells it each time, until something is added")
    void closedAfterSevenDays() {
        String cart = lan.add(tea, 2).get("cartId");
        age("170 hours");
        for (int i = 0; i < 2; i++) {
            Answer page = lan.page();
            assertThat(page.counts()).isEqualTo("null/0/0");
            assertThat(page.<String>get("closedCart.cartId")).isEqualTo(cart);
            assertThat(page.<Integer>get("closedCart.itemCount")).isEqualTo(2);
            assertThat(Duration.between(Instant.parse(page.get("closedCart.closedAt")), Instant.now()))
                    .as("when the 7 days ended, not when the page was opened")
                    .isBetween(Duration.ofMinutes(119), Duration.ofMinutes(121));
        }
        String line = lan.add(tea, 1).get("line.lineId");
        assertThat(lan.page().<Object>get("closedCart")).isNull();
        lan.remove(line);
        assertThat(lan.page().<Object>get("closedCart")).as("a live cart, though empty").isNull();
        age("169 hours");
        assertThat(lan.page().<Object>get("closedCart")).as("the newest closed one was empty").isNull();
    }

    @Test
    @DisplayName("a cart closed 30 days ago is not told any more")
    void closedLongAgo() {
        lan.add(tea, 2);
        age("888 hours"); // 168 + 720
        assertThat(lan.page().<Object>get("closedCart")).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM carts", String.class)).isEqualTo("ABANDONED");
        jdbc.update("UPDATE carts SET closed_at = now() - interval '719 hours'");
        assertThat(lan.page().<Object>get("closedCart")).isNotNull();
        assertThat(customer().page().<Object>get("closedCart")).isNull();
    }

    @Test
    @DisplayName("a cart being ordered is shown as such, also after 7 days, and nothing is written; after the order nothing tells of 7 days")
    void beingOrdered() {
        lan.add(tea, 2);
        assertThat(lan.page().<String>get("status")).isEqualTo("ACTIVE");
        age("200 hours");
        startOrdering(lan);
        String before = carts();
        Answer page = lan.page();
        assertThat(page.<String>get("status")).isEqualTo("CHECKING_OUT");
        assertThat(page.counts()).isEqualTo("1/2/1");
        assertThat(page.<List<?>>get("stores")).hasSize(1);
        assertThat(carts()).isEqualTo(before);

        jdbc.update("INSERT INTO carts SELECT gen_random_uuid(), customer_id, 'ABANDONED', 1, now() - interval '300 hours', now(), "
                + "now() - interval '132 hours' FROM carts");
        jdbc.update("INSERT INTO cart_lines SELECT gen_random_uuid(), (SELECT id FROM carts WHERE status = 'ABANDONED'), merchant_id, "
                + "store_id, product_id, sku, quantity, store_name, product_name, sku_name, thumbnail_url, price, currency, added_at, "
                + "updated_at FROM cart_lines");
        jdbc.update("UPDATE carts SET status = 'CHECKED_OUT', closed_at = now() WHERE status = 'CHECKING_OUT'");
        Answer after = lan.page();
        assertThat(after.counts()).isEqualTo("null/0/0");
        assertThat(after.<Object>get("status")).isNull();
        assertThat(after.<Object>get("closedCart")).as("the newest closed cart was ordered").isNull();
    }

    @Test
    @DisplayName("the digest: the same for the same page, another after a new price or a change, none while a price is not known")
    void pricesDigest() {
        String line = lan.add(tea, 2).get("line.lineId");
        String first = lan.page().get("pricesDigest");
        assertThat(first).isNotBlank();
        assertThat(lan.page().<String>get("pricesDigest")).isEqualTo(first);
        OTHERS.sell(tea, "125000");
        String dearer = lan.page().get("pricesDigest");
        assertThat(dearer).isNotEqualTo(first);
        lan.set(line, 2, "\"no sugar\"");
        assertThat(lan.page().<String>get("pricesDigest")).as("a note raises the version").isNotEqualTo(dearer);
        OTHERS.sell(tea, "-1");
        Answer broken = lan.page();
        assertThat(broken.<List<String>>get("stores[0].lines[0].flags")).containsExactly("PRICE_INVALID");
        assertThat(broken.<Boolean>get("checkoutBlocked")).isTrue();
        assertThat(broken.<Object>get("pricesDigest")).isNull();
        OTHERS.storesDown(true);
        assertThat(lan.page().<Object>get("pricesDigest")).isNull();
    }
}
