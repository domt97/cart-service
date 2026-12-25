package com.dotran.oms.cart;

import com.dotran.oms.cart.support.CartClient;
import com.dotran.oms.cart.support.CartClient.Answer;
import com.dotran.oms.cart.support.PostgresIT;
import com.dotran.oms.cart.support.TestItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/** Flyway needs two connections at the start, so the pool has two and the first test keeps one for itself. */
@TestPropertySource(properties = {"spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.connection-timeout=1000", "spring.datasource.hikari.validation-timeout=500",
        "spring.datasource.hikari.data-source-properties.socketTimeout=2"})
@DisplayName("Database connections")
class ConnectionUseIT extends PostgresIT {

    @Autowired
    private DataSource dataSource;

    @Test
    @DisplayName("an add and the page hold none while the other services are asked")
    void noneWhileAsking() throws Exception {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("TEA"), "1");
        for (Supplier<Answer> call : List.<Supplier<Answer>>of(() -> lan.add(tea, 1), lan::page)) {
            CountDownLatch asked = new CountDownLatch(1);
            CountDownLatch goOn = new CountDownLatch(1);
            OTHERS.beforeStoresAnswer(() -> {
                asked.countDown();
                await(goOn);
            });
            try (Connection taken = dataSource.getConnection()) {
                CompletableFuture<Answer> answer = CompletableFuture.supplyAsync(call);
                assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(lan.summary().status()).as("another request gets the last connection").isEqualTo(200);
                goOn.countDown();
                assertThat(answer.get(5, TimeUnit.SECONDS).status()).isEqualTo(200);
            }
        }
    }

    @Test
    @DisplayName("a database that does not answer: 503 CART_BUSY for a read and a write, then the service works again")
    void frozen() {
        CartClient lan = customer();
        TestItem tea = OTHERS.sell(TestItem.of("TEA"), "1");
        String line = lan.add(tea, 1).get("line.lineId");
        whileFrozen(() -> {
            for (Answer answer : new Answer[]{lan.page(), lan.summary(), lan.set(line, 2)}) {
                assertThat(answer.status()).as(answer.body()).isEqualTo(503);
                assertThat(answer.code()).isEqualTo("CART_BUSY");
            }
        });
        assertThat(lan.set(line, 3).status()).isEqualTo(200);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
