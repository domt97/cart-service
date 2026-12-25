package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.dto.StoreFacts;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.rest.client.ServiceTokenClient;
import com.dotran.oms.core.rest.client.ServiceTokenProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Against a real HTTP server that also hands out the service token. */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("The call to stores-service")
class InternalCallsTest {

    private static final String TOKEN = "ZQTOKEN";
    private static final StoreId STORE = StoreId.newStoreId();
    private static final MerchantId MERCHANT = MerchantId.newMerchantId();
    private static final List<StoreItems> ITEMS = List.of(new StoreItems(MERCHANT, STORE, List.of(new SkuCode("ZQSKU"))));
    private static final Duration LONG = Duration.ofSeconds(10);

    interface Answer {
        void to(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CountDownLatch end = new CountDownLatch(1);
    private final HttpServer server;
    private volatile Answer tokenAnswer = exchange -> answer(exchange, 200, "{\"access_token\":\"" + TOKEN + "\",\"expires_in\":300}");
    private volatile Answer storeAnswer;
    private volatile HttpExchange seen;
    private volatile String seenBody;
    private final StoresCartItemsClient client;

    InternalCallsTest() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        server.createContext("/token", exchange -> run(tokenAnswer, exchange));
        server.createContext(StoresCartItemsClient.PATH, exchange -> {
            seen = exchange;
            seenBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            run(storeAnswer, exchange);
        });
        server.start();
        CartMetrics metrics = new CartMetrics(registry);
        ServiceTokenProperties token = new ServiceTokenProperties();
        token.setClientId("cart-service");
        token.setClientSecret("ZQSECRET");
        token.setUri(url() + "/token");
        client = new StoresCartItemsClient(new InternalCalls("stores", URI.create(url()), Duration.ofMillis(500),
                new ServiceTokenClient(token, Clock.systemUTC(), metrics::tokenFailed), metrics));
    }

    @AfterEach
    void stop() {
        end.countDown();
        server.stop(0);
        threads.shutdownNow();
        MDC.clear();
    }

    private String url() {
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
    }

    private static void run(Answer answer, HttpExchange exchange) {
        try (exchange) {
            answer.to(exchange);
        } catch (IOException e) {
            // the caller has gone
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private Optional<Map<StoreId, StoreFacts>> ask(Duration timeLeft) {
        return client.factsOf(ITEMS, timeLeft);
    }

    private double unknown(String reason) {
        return registry.counter("cart.facts.unknown", "source", "stores", "reason", reason).count();
    }

    @Test
    @DisplayName("sends the items, the service token and the request id; reads the facts, unknown fields and statuses included")
    void facts() {
        MDC.put(MdcKeys.REQUEST_ID, "r-1");
        storeAnswer = exchange -> answer(exchange, 200, """
                {"now":"2026-12-25T09:00:00Z","stores":[null,{"storeId":"%s","found":true,"name":"Tea House","status":"NEW_ONE",
                 "merchantStatus":"ACTIVE","currency":"VND","open":false,"reasons":["NEW_REASON"],"more":{"x":1},
                 "skus":[{"sku":"ZQSKU","found":true,"productId":"%s","productName":"Tea","skuName":null,"thumbnailUrl":null,
                          "price":120000.50,"currency":"VND","status":"ACTIVE","productStatus":"PAUSED"},{"sku":"X"}]}]}
                """.formatted(STORE.getValue(), MERCHANT.getValue()));

        StoreFacts store = ask(LONG).orElseThrow().get(STORE);
        assertThat(store.name()).isEqualTo("Tea House");
        assertThat(store.open()).isFalse();
        assertThat(store.reasons()).containsExactly("NEW_REASON");
        assertThat(store.skus()).as("an entry that says nothing is left out").containsOnlyKeys("ZQSKU");
        assertThat(store.skus().get("ZQSKU").price()).isEqualTo(new BigDecimal("120000.50"));
        assertThat(store.skus().get("ZQSKU").onSale()).isFalse();

        assertThat(seen.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer " + TOKEN);
        assertThat(seen.getRequestHeaders().getFirst("X-Request-Id")).isEqualTo("r-1");
        assertThat(seenBody).isEqualTo("{\"stores\":[{\"merchantId\":\"" + MERCHANT.getValue() + "\",\"storeId\":\""
                + STORE.getValue() + "\",\"skus\":[\"ZQSKU\"]}]}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "merchantStatus", "open", "sku", "productId", "productName", "status", "productStatus", "skus"})
    @DisplayName("a found store or item without a field it always has is unknown, not \"not found\", and is counted")
    void incomplete(String missing) {
        String full = """
                {"stores":[{"storeId":"%s","found":true,"name":"Tea House","merchantStatus":"ACTIVE","open":true,"skus":[{"sku":"ZQSKU",
                "found":true,"productId":"%s","productName":"Tea","status":"ACTIVE","productStatus":"ACTIVE"}]}]}
                """.formatted(STORE.getValue(), MERCHANT.getValue());
        storeAnswer = exchange -> answer(exchange, 200, full);
        assertThat(ask(LONG).orElseThrow().get(STORE).skus()).containsKey("ZQSKU");
        assertThat(unknown("INCOMPLETE_ANSWER")).isZero();
        storeAnswer = exchange -> answer(exchange, 200, full.replace("\"" + missing + "\":", "\"renamed\":"));
        StoreFacts store = ask(LONG).orElseThrow().get(STORE);
        assertThat(store == null || store.skus().isEmpty()).isTrue();
        assertThat(unknown("INCOMPLETE_ANSWER")).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"401,REFUSED", "403,REFUSED", "302,FAILED", "400,FAILED", "500,FAILED", "503,FAILED"})
    @DisplayName("any other status is unknown, asked once and never followed")
    void status(int status, String reason, CapturedOutput output) {
        storeAnswer = exchange -> {
            exchange.getResponseHeaders().set("Location", "/token");
            answer(exchange, status, "ZQBODY");
        };
        assertThat(ask(LONG)).isEmpty();
        assertThat(unknown(reason)).isEqualTo(1);
        assertThat(output).contains("HTTP " + status).doesNotContain("ZQ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "ZQBODY", "[]", "{\"stores\":[{\"storeId\":\"ZQID\"}]}", "{\"stores\":7}"})
    @DisplayName("an answer that cannot be read is unknown and never quoted")
    void unreadable(String body, CapturedOutput output) {
        storeAnswer = exchange -> answer(exchange, 200, body);
        assertThat(ask(LONG)).isEmpty();
        assertThat(unknown("UNREADABLE_ANSWER")).isEqualTo(1);
        assertThat(output).doesNotContain("ZQ");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("no answer, or one that stops in the middle of its body, ends at the caller's time")
    void slow(boolean bodyStarted) {
        storeAnswer = exchange -> {
            if (bodyStarted) {
                exchange.sendResponseHeaders(200, 1000);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
            }
            end.await();
        };
        long start = System.nanoTime();
        assertThat(ask(Duration.ofMillis(500))).isEmpty();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(400), Duration.ofMillis(1500));
        assertThat(unknown("NO_ANSWER_IN_TIME")).isEqualTo(1);
    }

    @Test
    @DisplayName("a call that ran out of time is cut off, also in the middle of its body")
    void cutOff() throws Exception {
        CountDownLatch cut = new CountDownLatch(1);
        storeAnswer = exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try {
                while (!end.await(20, TimeUnit.MILLISECONDS)) {
                    exchange.getResponseBody().write(' ');
                    exchange.getResponseBody().flush();
                }
            } catch (IOException e) {
                cut.countDown();
            }
        };
        assertThat(ask(Duration.ofMillis(500))).isEmpty();
        assertThat(cut.await(2, TimeUnit.SECONDS)).as("the connection was closed").isTrue();
    }

    @Test
    @DisplayName("a slow token and a slow call share the time; without a token stores-service is not asked")
    void token() {
        tokenAnswer = exchange -> {
            end.await(600, TimeUnit.MILLISECONDS);
            answer(exchange, 200, "{\"access_token\":\"" + TOKEN + "\",\"expires_in\":300}");
        };
        storeAnswer = exchange -> end.await();
        long start = System.nanoTime();
        assertThat(ask(Duration.ofMillis(1000))).isEmpty();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(900), Duration.ofMillis(1500));
        assertThat(seen).as("asked with the token").isNotNull();
    }

    @Test
    @DisplayName("no token: not asked")
    void noToken() {
        tokenAnswer = exchange -> answer(exchange, 401, "{}");
        assertThat(ask(LONG)).isEmpty();
        assertThat(seen).isNull();
        assertThat(unknown("NO_TOKEN")).isEqualTo(1);
        assertThat(registry.counter("cart.service.token.failures", "reason", "REFUSED").count()).isEqualTo(1);
    }

    @Test
    @DisplayName("16 calls at once, the 17th is not sent; after their timeouts all 16 places are free again")
    void atMostSixteen() throws Exception {
        storeAnswer = exchange -> answer(exchange, 200, "{\"stores\":[]}");
        ask(LONG); // gets the token
        for (int round = 1; round <= 2; round++) {
            CountDownLatch arrived = new CountDownLatch(InternalCalls.MAX_CALLS);
            storeAnswer = exchange -> {
                arrived.countDown();
                end.await();
            };
            List<Future<Optional<Map<StoreId, StoreFacts>>>> calls = new ArrayList<>();
            for (int i = 0; i < InternalCalls.MAX_CALLS; i++) {
                calls.add(threads.submit(() -> ask(Duration.ofMillis(1500))));
            }
            assertThat(arrived.await(1400, TimeUnit.MILLISECONDS)).as("round " + round + ": 16 are sent").isTrue();
            assertThat(ask(LONG)).isEmpty();
            assertThat(unknown("TOO_MANY_CALLS")).isEqualTo(round);
            for (Future<Optional<Map<StoreId, StoreFacts>>> call : calls) {
                assertThat(call.get(5, TimeUnit.SECONDS)).isEmpty();
            }
        }
    }

    @Test
    @DisplayName("nobody listens: unknown at once")
    void down() {
        storeAnswer = exchange -> answer(exchange, 200, "{\"stores\":[]}");
        ask(LONG);
        server.stop(0);
        assertThat(ask(LONG)).isEmpty();
        assertThat(unknown("NOT_REACHABLE")).isEqualTo(1);
    }
}
