package com.dotran.oms.cart;

import com.dotran.oms.cart.application.repository.CartRepository;
import com.dotran.oms.cart.application.repository.CheckoutRepository;
import com.dotran.oms.cart.application.repository.HousekeepingRepository;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase;
import com.dotran.oms.cart.application.usecase.HousekeepingUseCase.Step;
import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import com.dotran.oms.core.domain.id.CustomerId;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Housekeeping")
class HousekeepingIT extends PostgresIT {

    @Autowired
    private HousekeepingUseCase housekeeping;
    @Autowired
    private HousekeepingRepository repository;
    @Autowired
    private CartRepository carts;
    @Autowired
    private CheckoutRepository checkoutRepository;
    @Autowired
    private PlatformTransactionManager manager;
    @Autowired
    private MeterRegistry registry;

    /** Carts of as many customers, each last used this long ago. */
    private void live(int count, String age) {
        jdbc.update("INSERT INTO carts SELECT gen_random_uuid(), gen_random_uuid(), 'ACTIVE', 1, now() - ?::interval, now(), null "
                + "FROM generate_series(1, ?)", age, count);
    }

    private void closed(int count, String age) {
        jdbc.update("INSERT INTO carts SELECT gen_random_uuid(), gen_random_uuid(), 'ABANDONED', 1, now() - ?::interval "
                + "- interval '168 hours', now(), now() - ?::interval FROM generate_series(1, ?)", age, age, count);
    }

    private void lineInEachCart() {
        jdbc.update("INSERT INTO cart_lines SELECT gen_random_uuid(), id, id, id, id, 'TEA', 1, 'S', 'P', null, null, 1, 'VND', "
                + "now(), now() FROM carts");
    }

    private void keys(int count, String age) {
        jdbc.update("INSERT INTO cart_add_keys SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), "
                + "gen_random_uuid(), 'TEA', 1, now() - ?::interval FROM generate_series(1, ?)", age, count);
    }

    private int count(String what) {
        return jdbc.queryForObject("SELECT count(*) FROM " + what, Integer.class);
    }

    private int run(Step step) {
        return housekeeping.run(step, () -> false);
    }

    private double closedByJob() {
        return registry.counter("cart.closed", "by", "JOB").count();
    }

    @Test
    @DisplayName("closes carts at 168 hours, all of them over several batches, with the end of the 7 days as closing time")
    void closes() {
        live(1203, "168 hours");
        live(3, "167 hours 59 minutes");
        double before = closedByJob();
        assertThat(run(Step.CLOSE_OVERDUE_CARTS)).isEqualTo(1203);
        assertThat(count("carts WHERE status = 'ACTIVE'")).isEqualTo(3);
        assertThat(count("carts WHERE closed_at = last_activity_at + interval '168 hours'")).isEqualTo(1203);
        assertThat(closedByJob() - before).isEqualTo(1203);
        assertThat(run(Step.CLOSE_OVERDUE_CARTS)).isZero();
    }

    @Test
    @DisplayName("deletes carts closed 30 days ago with their lines, and keys of 24 hours; nothing younger, no live cart")
    void deletes() {
        closed(120, "720 hours");
        closed(2, "719 hours 59 minutes");
        live(4, "2000 hours");
        lineInEachCart();
        keys(5, "24 hours");
        keys(2, "23 hours 59 minutes");
        assertThat(run(Step.DELETE_CLOSED_CARTS)).isEqualTo(120);
        assertThat(count("carts")).isEqualTo(6);
        assertThat(count("cart_lines")).isEqualTo(6);
        assertThat(run(Step.DELETE_ADD_KEYS)).isEqualTo(5);
        assertThat(count("cart_add_keys")).isEqualTo(2);
    }

    @Test
    @DisplayName("a cart that is being ordered is never closed or counted as overdue; an ordered one goes after 30 days, with its checkout")
    void ordered() {
        live(1, "2000 hours");
        jdbc.update("UPDATE carts SET status = 'CHECKING_OUT'");
        closed(2, "720 hours");
        closed(1, "719 hours");
        jdbc.update("UPDATE carts SET status = 'CHECKED_OUT' WHERE status = 'ABANDONED'");
        lineInEachCart();
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, requested_at, checkout_id, orders, decided_at) "
                + "SELECT id, version, customer_id, 'PLACED', now(), gen_random_uuid(), '[]', now() FROM carts WHERE status = 'CHECKED_OUT'");
        assertThat(repository.oldestOverdueSeconds()).isZero();
        assertThat(run(Step.CLOSE_OVERDUE_CARTS)).isZero();
        assertThat(run(Step.DELETE_CLOSED_CARTS)).isEqualTo(2);
        assertThat(count("carts WHERE status = 'CHECKING_OUT'")).isEqualTo(1);
        assertThat(count("cart_lines")).isEqualTo(2);
        assertThat(count("cart_checkouts")).isEqualTo(1);
    }

    @Test
    @DisplayName("checkouts decided 30 days ago go although their cart lives on; an open one and a younger one stay")
    void decidedCheckouts() {
        live(4, "1 hour");
        jdbc.update("UPDATE carts SET status = 'CHECKING_OUT' WHERE id = (SELECT id FROM carts LIMIT 1)");
        checkouts("720 hours", 1);
        checkouts("719 hours 59 minutes", 2);
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, content, requested_at, next_action_at) "
                + "SELECT id, version, customer_id, 'PLACING', '{}', now() - interval '900 hours', now() FROM carts WHERE status = 'CHECKING_OUT'");
        assertThat(run(Step.DELETE_DECIDED_CHECKOUTS)).isEqualTo(4);
        assertThat(count("cart_checkouts WHERE status = 'REJECTED' AND cart_version = 12")).isEqualTo(4);
        assertThat(count("cart_checkouts WHERE status = 'PLACING'")).isEqualTo(1);
        assertThat(count("carts")).isEqualTo(4);
    }

    /** A refused checkout for every cart, decided this long ago. */
    private void checkouts(String age, int number) {
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, requested_at, checkout_id, reasons, decided_at) "
                + "SELECT id, 10 + ?, customer_id, 'REJECTED', now() - ?::interval, gen_random_uuid(), '[]', now() - ?::interval FROM carts",
                number, age, age);
    }

    @Test
    @DisplayName("a cart another transaction holds is passed over without waiting; one used meanwhile stays open")
    void passesOver() throws Exception {
        live(3, "200 hours");
        UUID used = jdbc.queryForObject("SELECT id FROM carts LIMIT 1", UUID.class);
        try (Connection other = otherTransaction()) {
            update(other, "UPDATE carts SET last_activity_at = now() WHERE id = ?", used);
            assertThat(CompletableFuture.supplyAsync(() -> run(Step.CLOSE_OVERDUE_CARTS)).get(3, TimeUnit.SECONDS))
                    .isEqualTo(2);
            other.commit();
        }
        assertThat(run(Step.CLOSE_OVERDUE_CARTS)).isZero();
        assertThat(count("carts WHERE status = 'ACTIVE'")).isEqualTo(1);
    }

    @Test
    @DisplayName("two instances at once share the rows: each is done once")
    void twoInstances() throws Exception {
        live(3000, "200 hours");
        double before = closedByJob();
        CompletableFuture<Integer> other = CompletableFuture.supplyAsync(() -> run(Step.CLOSE_OVERDUE_CARTS));
        int mine = run(Step.CLOSE_OVERDUE_CARTS);
        int left = run(Step.CLOSE_OVERDUE_CARTS); // a batch short of rows ends a run
        assertThat(mine + left + other.get(20, TimeUnit.SECONDS) + run(Step.CLOSE_OVERDUE_CARTS)).isEqualTo(3000);
        assertThat(closedByJob() - before).isEqualTo(3000);
    }

    @Test
    @DisplayName("an add repeated while its old key is being deleted counts once; after that it is a new add")
    void keyBeingDeleted() throws Exception {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("TEA"), "1");
        UUID key = UUID.randomUUID();
        lan.add(tea, 1, key);
        jdbc.update("UPDATE cart_add_keys SET created_at = now() - interval '25 hours'");
        try (Connection other = otherTransaction()) {
            update(other, "DELETE FROM cart_add_keys");
            assertThat(lan.add(tea, 1, key).counts()).isEqualTo("1/1/1");
            other.commit();
        }
        assertThat(lan.add(tea, 1, key).counts()).isEqualTo("2/2/1");
    }

    @Test
    @DisplayName("how long the oldest overdue cart waits")
    void oldest() {
        assertThat(repository.oldestOverdueSeconds()).isZero();
        live(1, "10 hours");
        assertThat(repository.oldestOverdueSeconds()).isZero();
        live(1, "170 hours");
        live(1, "169 hours");
        assertThat(repository.oldestOverdueSeconds()).isBetween(7200.0, 7260.0);
    }

    @Test
    @DisplayName("with many carts every read and batch finds its rows by the index made for it")
    void indexes() {
        live(20_000, "10 hours");
        live(600, "200 hours");
        closed(20_000, "100 hours");
        closed(300, "800 hours");
        lineInEachCart();
        keys(20_000, "1 hour");
        keys(600, "30 hours");
        checkouts("1 hour", 1);
        jdbc.update("UPDATE cart_checkouts SET decided_at = now() - interval '800 hours' WHERE cart_id IN (SELECT id FROM carts LIMIT 600)");
        jdbc.update("INSERT INTO cart_checkouts (cart_id, cart_version, customer_id, status, content, requested_at, attempts, next_action_at) "
                + "SELECT id, 1000, customer_id, 'PLACING', '{}', now() - n % 2 * interval '18 minutes' - interval '2 minutes', 1, now() "
                + "FROM (SELECT id, customer_id, row_number() OVER () AS n FROM carts LIMIT 400) c");
        jdbc.execute("ANALYZE carts, cart_lines, cart_add_keys, cart_checkouts");
        CustomerId someone = CustomerId.of(jdbc.queryForObject("SELECT customer_id FROM carts WHERE status = 'ACTIVE' LIMIT 1",
                UUID.class));
        CustomerId before = CustomerId.of(jdbc.queryForObject("SELECT customer_id FROM carts WHERE status = 'ABANDONED' LIMIT 1",
                UUID.class));

        uses("uk_carts_open", true, () -> carts.findOpen(someone));
        uses("uk_cart_lines_item", true, () -> carts.findOpen(someone));
        uses("uk_carts_open", true, () -> carts.summary(someone));
        uses("ix_carts_newest_closed", true, () -> carts.newestClosed(before));
        uses("ix_carts_activity", true, repository::oldestOverdueSeconds);
        // The planner may read this small table as a whole to join the 500 picked rows; picking them must not.
        uses("ix_carts_activity", false, () -> repository.closeOverdueCarts(500));
        uses("ix_carts_closed", false, () -> repository.deleteClosedCarts(100));
        uses("ix_cart_add_keys_created", false, () -> repository.deleteAddKeys(500));
        uses("ix_cart_checkouts_decided", false, () -> repository.deleteDecidedCheckouts(500));
        uses("ix_cart_checkouts_due", false, () -> assertThat(checkoutRepository.sendDue(50)).isEqualTo(50));
        uses("ix_cart_checkouts_due", false, () -> assertThat(checkoutRepository.takeNextToAsk()).isPresent());
    }

    /** By Postgres's own counters, for the very SQL of the service. */
    private void uses(String index, boolean only, Runnable work) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            long scans = scans(index);
            long whole = scans("carts") + scans("cart_lines");
            work.run();
            assertThat(scans(index)).as(index).isGreaterThan(scans);
            if (only) {
                assertThat(scans("carts") + scans("cart_lines")).as("tables read as a whole").isEqualTo(whole);
            }
            status.setRollbackOnly();
        });
    }

    private long scans(String relation) {
        return jdbc.queryForObject("SELECT pg_stat_get_xact_numscans(?::regclass)", Long.class, relation);
    }
}
