package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CartClient.Answer;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The races of oms-workspace {@code flows/cart.md}; where the order matters, the other side is held open. */
@DisplayName("Races on a cart")
class CartRaceIT extends PostgresIT {

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private CartClient lan;
    private TestItem tea;

    @BeforeEach
    void sell() {
        lan = customer();
        tea = OTHERS.sell(TestItem.of("TEA"), "120000");
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    interface Held {
        void by(Connection other) throws Exception;
    }

    /** The service's call starts while {@code other} holds its change, must wait for it, and ends after its commit. */
    private Answer against(Held change, Callable<Answer> call) throws Exception {
        try (Connection other = otherTransaction()) {
            change.by(other);
            Future<Answer> answer = threads.submit(call);
            awaitWaiting(1);
            assertThat(answer.isDone()).isFalse();
            other.commit();
            return answer.get(10, TimeUnit.SECONDS);
        }
    }

    private List<Answer> atOnce(List<Callable<Answer>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Answer>> running = new ArrayList<>();
        for (Callable<Answer> call : calls) {
            running.add(threads.submit(() -> {
                start.await();
                return call.call();
            }));
        }
        start.countDown();
        List<Answer> answers = new ArrayList<>();
        for (Future<Answer> each : running) {
            answers.add(each.get(20, TimeUnit.SECONDS));
        }
        return answers;
    }

    @Test
    @DisplayName("one key sent 8 times at once counts once")
    void oneKey() throws Exception {
        UUID key = UUID.randomUUID();
        List<Answer> answers = atOnce(IntStream.range(0, 8).<Callable<Answer>>mapToObj(n -> () -> lan.add(tea, 2, key)).toList());
        assertThat(answers).allSatisfy(answer -> assertThat(answer.counts()).as(answer.body()).isEqualTo("1/2/1"));
    }

    @Test
    @DisplayName("8 first adds at once: one live cart, nothing lost")
    void firstAdds() throws Exception {
        List<Callable<Answer>> calls = new ArrayList<>();
        for (int n = 0; n < 8; n++) {
            TestItem item = n % 2 == 0 ? tea : OTHERS.sell(tea.and("S" + n), "1");
            calls.add(() -> lan.add(item, 3));
        }
        assertThat(atOnce(calls)).allSatisfy(answer -> assertThat(answer.status()).as(answer.body()).isEqualTo(200));
        assertThat(lan.summary().counts()).isEqualTo("8/24/5");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM carts", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("a first add waits for another first add and uses its cart")
    void firstAddWaits() throws Exception {
        UUID cart = UUID.randomUUID();
        Answer answer = against(other -> update(other, "INSERT INTO carts (id, customer_id, status, version, last_activity_at, "
                + "created_at) VALUES (?, ?, 'ACTIVE', 0, now(), now())", cart, lan.id), () -> lan.add(tea, 1));
        assertThat(answer.<String>get("cartId")).isEqualTo(cart.toString());
        assertThat(answer.counts()).isEqualTo("1/1/1");
    }

    @Test
    @DisplayName("an add waits for the same add that is not committed yet, and answers its cart")
    void sameKeyWaits() throws Exception {
        UUID key = UUID.randomUUID();
        UUID cart = UUID.randomUUID();
        Answer answer = against(other -> {
            update(other, "INSERT INTO cart_add_keys VALUES (?, ?, ?, ?, ?, 'TEA', 2, now())", lan.id, key, tea.merchantId(),
                    tea.storeId(), tea.productId());
            update(other, "INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) "
                    + "VALUES (?, ?, 'ACTIVE', 1, now(), now())", cart, lan.id);
            update(other, "INSERT INTO cart_lines VALUES (gen_random_uuid(), ?, ?, ?, ?, 'TEA', 2, 'S', 'P', null, null, 1, 'VND', "
                    + "now(), now())", cart, tea.merchantId(), tea.storeId(), tea.productId());
        }, () -> lan.add(tea, 2, key));
        assertThat(answer.<String>get("cartId")).isEqualTo(cart.toString());
        assertThat(answer.counts()).isEqualTo("1/2/1");
    }

    @Test
    @DisplayName("two adds on an overdue cart: the second uses the new cart of the first")
    void addsOnOverdueCart() throws Exception {
        lan.add(tea, 5);
        jdbc.update("UPDATE carts SET last_activity_at = now() - interval '200 hours'");
        UUID fresh = UUID.randomUUID();
        Answer answer = against(other -> {
            closeAll(other);
            update(other, "INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) "
                    + "VALUES (?, ?, 'ACTIVE', 4, now(), now())", fresh, lan.id);
        }, () -> lan.add(tea, 1));
        assertThat(answer.<String>get("cartId")).isEqualTo(fresh.toString());
        assertThat(answer.counts()).isEqualTo("5/1/1");
    }

    @Test
    @DisplayName("an add against the job that closes the cart starts a new one")
    void addAgainstClosing() throws Exception {
        String old = lan.add(tea, 5).get("cartId");
        Answer answer = against(this::closeAll, () -> lan.add(tea, 1));
        assertThat(answer.counts()).isEqualTo("1/1/1");
        assertThat(answer.<String>get("cartId")).isNotEqualTo(old);
    }

    @Test
    @DisplayName("a quantity against the job: 404; a removal: 200")
    void changeAgainstClosing() throws Exception {
        String line = lan.add(tea, 5).get("line.lineId");
        assertThat(against(this::closeAll, () -> lan.set(line, 1)).code()).isEqualTo("LINE_NOT_FOUND");
        String next = lan.add(tea, 5).get("line.lineId");
        assertThat(against(this::closeAll, () -> lan.remove(next)).counts()).isEqualTo("null/0/0");
    }

    @Test
    @DisplayName("the page against the job that closes the cart: the closed cart is told")
    void pageAgainstClosing() throws Exception {
        String cart = lan.add(tea, 5).get("cartId");
        jdbc.update("UPDATE carts SET last_activity_at = now() - interval '2 hours'");
        Answer page = against(this::closeAll, lan::page);
        assertThat(page.counts()).isEqualTo("null/0/0");
        assertThat(page.<String>get("closedCart.cartId")).isEqualTo(cart);
    }

    @Test
    @DisplayName("the page of an overdue cart against an add on another device: the new cart")
    void pageAgainstAdd() throws Exception {
        lan.add(tea, 5);
        jdbc.update("UPDATE carts SET last_activity_at = now() - interval '200 hours'");
        UUID fresh = UUID.randomUUID();
        Answer page = against(other -> {
            closeAll(other);
            update(other, "INSERT INTO carts (id, customer_id, status, version, last_activity_at, created_at) "
                    + "VALUES (?, ?, 'ACTIVE', 1, now(), now())", fresh, lan.id);
        }, lan::page);
        assertThat(page.<String>get("cartId")).isEqualTo(fresh.toString());
        assertThat(page.<Object>get("closedCart")).isNull();
    }

    @Test
    @DisplayName("the page never mixes the version of one moment with the lines of another")
    void pageWhileAdding() throws Exception {
        lan.add(tea, 1);
        Future<?> adds = threads.submit(() -> {
            for (int n = 0; n < 60; n++) {
                lan.add(OTHERS.sell(tea.and("S" + n), "1"), 1);
            }
        });
        int pages = 0;
        while (!adds.isDone()) {
            Answer page = lan.page();
            assertThat(page.<Integer>get("version")).as("each add is one line").isEqualTo(page.<Integer>get("lineCount"));
            assertThat(page.<List<?>>get("stores[0].lines")).hasSize(page.<Integer>get("lineCount"));
            pages++;
        }
        adds.get();
        assertThat(pages).isGreaterThan(5);
        assertThat(lan.page().counts()).isEqualTo("61/61/61");
    }

    private void closeAll(Connection other) throws Exception {
        assertThat(update(other, "UPDATE carts SET status = 'ABANDONED', closed_at = now() WHERE status = 'ACTIVE'")).isEqualTo(1);
    }

    @Test
    @DisplayName("emptying the cart against another device's change: 409, nothing removed")
    void clearAgainstAdd() throws Exception {
        String cart = lan.add(tea, 5).get("cartId");
        Answer answer = against(other -> update(other, "UPDATE carts SET version = version + 1"), () -> lan.clear(cart, 1));
        assertThat(answer.code()).isEqualTo("CART_CHANGED");
        assertThat(lan.summary().counts()).isEqualTo("2/5/1");
    }

    @Test
    @DisplayName("a change against a checkout that starts: 409, nothing written, and the key of an add stays free")
    void changeAgainstCheckout() throws Exception {
        Answer added = lan.add(tea, 5);
        String line = added.get("line.lineId");
        UUID key = UUID.randomUUID();
        List<Callable<Answer>> calls = List.of(() -> lan.add(tea, 1, key), () -> lan.set(line, 1), () -> lan.remove(line),
                () -> lan.clear(added.get("cartId"), 1));
        for (Callable<Answer> call : calls) {
            assertThat(against(this::startCheckout, call).code()).isEqualTo("CHECKOUT_IN_PROGRESS");
            assertThat(lan.summary().counts()).isEqualTo("1/5/1");
            jdbc.update("UPDATE carts SET status = 'ACTIVE'");
        }
        assertThat(lan.add(tea, 1, key).counts()).isEqualTo("2/6/1");
    }

    @Test
    @DisplayName("the page of a cart not used for hours against a checkout that starts: shown as being ordered")
    void pageAgainstCheckout() throws Exception {
        lan.add(tea, 5);
        jdbc.update("UPDATE carts SET last_activity_at = now() - interval '2 hours'");
        Answer page = against(this::startCheckout, lan::page);
        assertThat(page.<String>get("status")).isEqualTo("CHECKING_OUT");
        assertThat(page.counts()).isEqualTo("1/5/1");
    }

    @Test
    @DisplayName("an add against the order that succeeds: a new cart; what was ordered stays as it was")
    void addAgainstPlacedOrder() throws Exception {
        String ordered = lan.add(tea, 5).get("cartId");
        startOrdering(lan);
        Answer answer = against(other -> update(other, "UPDATE carts SET status = 'CHECKED_OUT', closed_at = now()"),
                () -> lan.add(tea, 1));
        assertThat(answer.counts()).isEqualTo("1/1/1");
        assertThat(answer.<String>get("cartId")).isNotEqualTo(ordered);
        assertThat(jdbc.queryForObject("SELECT quantity FROM cart_lines WHERE cart_id = ?::uuid", Integer.class, ordered)).isEqualTo(5);
    }

    @Test
    @DisplayName("changes against the order that is refused: the cart is open again with a new version, so emptying the old one is 409")
    void changeAgainstRefusedOrder() throws Exception {
        Answer added = lan.add(tea, 5);
        startOrdering(lan);
        assertThat(against(this::reopen, () -> lan.clear(added.get("cartId"), 1)).code()).isEqualTo("CART_CHANGED");
        startOrdering(lan);
        assertThat(against(this::reopen, () -> lan.set(added.get("line.lineId"), 7)).counts()).isEqualTo("4/7/1");
    }

    private void reopen(Connection other) throws Exception {
        assertThat(update(other, "UPDATE carts SET status = 'ACTIVE', version = version + 1, last_activity_at = now()")).isEqualTo(1);
    }

    private void startCheckout(Connection other) throws Exception {
        assertThat(update(other, "UPDATE carts SET status = 'CHECKING_OUT' WHERE status = 'ACTIVE'")).isEqualTo(1);
    }

    @Test
    @DisplayName("a quantity against emptying: the lines are read after the wait, so 404")
    void setAgainstClear() throws Exception {
        String line = lan.add(tea, 5).get("line.lineId");
        Answer answer = against(other -> {
            update(other, "UPDATE carts SET version = version + 1");
            update(other, "DELETE FROM cart_lines");
        }, () -> lan.set(line, 9));
        assertThat(answer.code()).isEqualTo("LINE_NOT_FOUND");
    }

    @Test
    @DisplayName("a removal against emptying: 200, nothing left to do")
    void removeAgainstClear() throws Exception {
        String line = lan.add(tea, 5).get("line.lineId");
        Answer answer = against(other -> {
            update(other, "UPDATE carts SET version = version + 1");
            update(other, "DELETE FROM cart_lines");
        }, () -> lan.remove(line));
        assertThat(answer.counts()).isEqualTo("2/0/0");
    }

    @Test
    @DisplayName("a cart that stays locked: 503 CART_BUSY after 5 seconds, nothing written; the same add then works")
    void busy() throws Exception {
        lan.add(tea, 5);
        UUID key = UUID.randomUUID();
        try (Connection other = otherTransaction()) {
            update(other, "UPDATE carts SET version = version");
            long start = System.nanoTime();
            Answer answer = lan.add(tea, 1, key);
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isBetween(4000L, 8000L);
            assertThat(answer.status()).isEqualTo(503);
            assertThat(answer.code()).isEqualTo("CART_BUSY");
            assertThat(answer.retryAfter()).isEqualTo("1");
            other.rollback();
        }
        assertThat(lan.add(tea, 1, key).counts()).isEqualTo("2/6/1");
    }
}
