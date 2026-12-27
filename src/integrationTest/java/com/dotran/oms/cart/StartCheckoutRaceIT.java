package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CartClient.Answer;
import com.dotran.oms.cart.support.CheckoutIT;
import com.dotran.oms.cart.support.TestItem;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Where the order matters, the other side is a transaction that the test holds open. */
@DisplayName("Races on an order")
class StartCheckoutRaceIT extends CheckoutIT {

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private CartClient lan;
    private String line;
    private ObjectNode body;

    @BeforeEach
    void cart() {
        recordSends();
        lan = customer();
        line = lan.add(OTHERS.sell(TestItem.of("TEA"), "1000"), 2).get("line.lineId");
        body = orderOf(lan.page());
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
        stopRecording();
    }

    /** What the first press, with these delivery data, and maybe the answer to it, leave behind. */
    private void firstPress(Connection other, String state, String delivery) throws SQLException {
        update(other, "INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, content, requested_at, next_action_at) "
                + "SELECT id, version, customer_id, 'PLACING', jsonb_build_object('delivery', ?::jsonb, 'stores', '[]'::jsonb), now(), now() "
                + "FROM carts WHERE customer_id = ?", delivery, lan.id);
        switch (state) {
            case "PLACED" -> update(other, "UPDATE carts SET status = 'CHECKED_OUT', closed_at = now() WHERE customer_id = ?", lan.id);
            case "REJECTED" -> update(other, "UPDATE carts SET version = version + 1 WHERE customer_id = ?", lan.id);
            default -> {
                update(other, "UPDATE carts SET status = 'CHECKING_OUT' WHERE customer_id = ?", lan.id);
                return;
            }
        }
        update(other, "UPDATE cart_checkouts SET status = ?, content = NULL, next_action_at = NULL, decided_at = now(), checkout_id = cart_id, "
                + (state.equals("PLACED") ? "orders = jsonb_build_array(jsonb_build_object('orderId', cart_id, 'merchantId', cart_id, 'storeId', "
                + "cart_id, 'orderNumber', 'HN-1'))" : "reasons = '[]'") + " WHERE customer_id = ?", state, lan.id);
    }

    private void isRepeated(Answer answer, String state) {
        assertThat(answer.status()).as(answer.body()).isEqualTo(202);
        assertThat(answer.<Boolean>get("repeated")).isTrue();
        assertThat(answer.<String>get("status")).isEqualTo(state);
        assertThat(count("cart_checkouts")).isEqualTo(1);
        assertThat(count("sent")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLACING", "PLACED", "REJECTED"})
    @DisplayName("a press that waits for the lock of the first one finds its checkout, open or decided")
    void waitsForTheLock(String state) throws Exception {
        try (Connection first = otherTransaction()) {
            update(first, "UPDATE carts SET version = version WHERE customer_id = ?", lan.id);
            Future<Answer> second = threads.submit(() -> lan.order(body.toString()));
            awaitWaiting(1);
            assertThat(OTHERS.storeCalls.get()).as("it is in its second transaction").isEqualTo(3);
            firstPress(first, state, DELIVERY);
            first.commit();
            isRepeated(second.get(10, TimeUnit.SECONDS), state);
        }
    }

    /** Whichever table is read second is the one that waits: with the checkout read first, holding {@code carts} would show CART_CHANGED. */
    @ParameterizedTest
    @CsvSource({"cart_checkouts, PLACING", "cart_checkouts, PLACED", "cart_checkouts, REJECTED", "carts, PLACING", "carts, PLACED", "carts, REJECTED"})
    @DisplayName("the first press commits between the two reads of the second one: found, never CART_CHANGED")
    void betweenTheReads(String table, String state) throws Exception {
        try (Connection first = otherTransaction()) {
            update(first, "LOCK TABLE " + table + " IN ACCESS EXCLUSIVE MODE");
            Future<Answer> second = threads.submit(() -> lan.order(body.toString()));
            awaitWaiting(1);
            firstPress(first, state, DELIVERY);
            first.commit();
            isRepeated(second.get(10, TimeUnit.SECONDS), state);
        }
    }

    @ParameterizedTest
    @CsvSource({"PLACING, 409", "REJECTED, 202"})
    @DisplayName("the first press has another address: that one counts, and the second is told while it is open")
    void otherAddress(String state, int status) throws Exception {
        try (Connection first = otherTransaction()) {
            update(first, "UPDATE carts SET version = version WHERE customer_id = ?", lan.id);
            Future<Answer> second = threads.submit(() -> lan.order(body.toString()));
            awaitWaiting(1);
            firstPress(first, state, DELIVERY.replace("Hoàn Kiếm", "Ba Đình"));
            first.commit();
            Answer answer = second.get(10, TimeUnit.SECONDS);
            assertThat(answer.status()).as(answer.body()).isEqualTo(status);
            assertThat(answer.body()).contains(status == 409 ? "CHECKOUT_CONTENT_CHANGED" : "\"repeated\":true");
            assertThat(count("sent")).isZero();
        }
    }

    @Test
    @DisplayName("8 presses at once, half of them with another address: one order, and nobody is told that a second one was started")
    void atOnce() throws Exception {
        ObjectNode other = body.deepCopy();
        ((ObjectNode) other.get("delivery")).put("phone", "9");
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Answer>> running = new ArrayList<>();
        for (int n = 0; n < 8; n++) {
            String mine = (n % 2 == 0 ? body : other).toString();
            running.add(threads.submit(() -> {
                start.await();
                return lan.order(mine);
            }));
        }
        start.countDown();
        List<Integer> statuses = new ArrayList<>();
        int started = 0;
        for (Future<Answer> each : running) {
            Answer answer = each.get(20, TimeUnit.SECONDS);
            statuses.add(answer.status());
            started += answer.body().contains("\"repeated\":false") ? 1 : 0;
            assertThat(answer.body()).containsAnyOf("\"repeated\"", "CHECKOUT_CONTENT_CHANGED");
        }
        assertThat(started).isEqualTo(1);
        assertThat(statuses).containsOnly(202, 409);
        assertThat(statuses.stream().filter(status -> status == 202)).hasSize(4);
        assertThat(count("cart_checkouts")).isEqualTo(1);
        assertThat(count("sent")).isEqualTo(1);
    }

    @Test
    @DisplayName("the cart changes while the services are asked: refused, nothing is ordered")
    void changedMeanwhile() {
        OTHERS.beforeStoresAnswer(() -> lan.set(line, 3));
        assertThat(lan.order(body.toString()).code()).isEqualTo("CART_CHANGED");
        assertThat(cartStatus(lan)).isEqualTo("ACTIVE2");
        assertThat(count("cart_checkouts")).isZero();
    }

    @Test
    @DisplayName("the 7 days end while the services are asked: refused, and the cart stays closed")
    void endedMeanwhile() {
        OTHERS.beforeStoresAnswer(() -> jdbc.update("UPDATE carts SET last_activity_at = now() - interval '169 hours'"));
        assertThat(lan.order(body.toString()).code()).isEqualTo("CART_CHANGED");
        assertThat(cartStatus(lan)).isEqualTo("ABANDONED1");
        assertThat(count("cart_checkouts")).isZero();
    }

    @Test
    @DisplayName("the cart stays locked by somebody else: 503 CART_BUSY after 5 s, nothing is written, and the same request works later")
    void busy() throws Exception {
        String before = everything();
        try (Connection other = otherTransaction()) {
            update(other, "UPDATE carts SET version = version WHERE customer_id = ?", lan.id);
            Answer answer = lan.order(body.toString());
            assertThat(answer.status()).as(answer.body()).isEqualTo(503);
            assertThat(answer.code()).isEqualTo("CART_BUSY");
            assertThat(answer.retryAfter()).isEqualTo("1");
            other.rollback();
        }
        assertThat(everything()).isEqualTo(before);
        assertThat(lan.order(body.toString()).<Boolean>get("repeated")).isFalse();
    }

    @Test
    @DisplayName("a change that waits for the order is refused")
    void changeWaits() throws Exception {
        try (Connection first = otherTransaction()) {
            firstPress(first, "PLACING", DELIVERY);
            Future<Answer> change = threads.submit(() -> lan.set(line, 9));
            awaitWaiting(1);
            first.commit();
            assertThat(change.get(10, TimeUnit.SECONDS).code()).isEqualTo("CHECKOUT_IN_PROGRESS");
        }
    }
}
