package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.client.OrderCheckoutsClient.Answer;
import com.dotran.oms.cart.application.client.OrderCheckoutsClient.State;
import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Placed;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Rejected;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.rest.client.ServiceTokenClient;
import com.dotran.oms.core.rest.client.ServiceTokenProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/** Against a real HTTP server that also hands out the service token. */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Asking order-service about a checkout")
class OrderCheckoutsTest {

    private static final String ID = "\"5b0c1c52-0b5e-4a57-9d3c-6f0a7f0a1c11\"";
    private static final String ORDER = "{\"orderId\":" + ID + ",\"merchantId\":" + ID + ",\"storeId\":" + ID + ",\"orderNumber\":\"ZQNUMBER\"}";

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CountDownLatch end = new CountDownLatch(1);
    private final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    private final OrderCheckouts client;
    private final CheckoutKey key = new CheckoutKey(CustomerId.newCustomerId(), CartId.of(UUID.randomUUID()), 7);
    private volatile int tokenStatus = 200;
    private volatile int status = 200;
    private volatile String body = "";
    private volatile boolean hangs;
    private volatile String seen;

    OrderCheckoutsTest() throws IOException {
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean token = exchange.getRequestURI().getPath().equals("/token");
            if (!token) {
                seen = exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                        + exchange.getRequestHeaders().getFirst("Authorization") + " " + request;
                if (hangs) {
                    try {
                        end.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            byte[] bytes = (token ? "{\"access_token\":\"ZQTOKEN\",\"expires_in\":300}" : body).getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.sendResponseHeaders(token ? tokenStatus : status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        String url = "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
        CartMetrics metrics = new CartMetrics(registry);
        ServiceTokenProperties token = new ServiceTokenProperties();
        token.setClientId("cart-service");
        token.setClientSecret("ZQSECRET");
        token.setUri(url + "/token");
        ServiceTokenClient serviceToken = new ServiceTokenClient(token, Clock.systemUTC(), metrics::tokenFailed);
        client = new OrderCheckouts(serviceToken, new InternalCalls("order", URI.create(url), Duration.ofMillis(500), serviceToken, metrics));
    }

    @AfterEach
    void stop() {
        end.countDown();
        server.stop(0);
        threads.shutdownNow();
    }

    private Answer ask() {
        return client.expire(key, Duration.ofSeconds(5));
    }

    private double unknown(String reason) {
        Counter counter = registry.find("cart.facts.unknown").tags("source", "order", "reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    @DisplayName("names customer, cart and version, with the service token; PLACED brings the orders")
    void placed() throws Exception {
        body = "{\"status\":\"PLACED\",\"checkoutId\":" + ID + ",\"orders\":[" + ORDER + "],\"reasons\":[],\"new\":1}";
        Answer answer = ask();
        assertThat(answer.state()).isEqualTo(State.DECIDED);
        assertThat(((Placed) answer.outcome()).orders()).singleElement().satisfies(order -> assertThat(order.orderNumber()).isEqualTo("ZQNUMBER"));
        assertThat(seen).startsWith("POST /internal/v1/order/customers/" + key.customerId().getValue() + "/checkouts/by-key/expire Bearer ZQTOKEN ");
        assertThat(new ObjectMapper().readTree(seen.substring(seen.indexOf('{')))).isEqualTo(new ObjectMapper()
                .readTree("{\"cartId\":\"" + key.cartId().getValue() + "\",\"cartVersion\":7}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REJECTED", "STALE", "EXPIRED"})
    @DisplayName("REJECTED, STALE and EXPIRED are refusals, with their reasons; a detail that cannot be read is left out")
    void refused(String status) {
        body = "{\"status\":\"" + status + "\",\"checkoutId\":" + ID + ",\"orders\":[],\"reasons\":[{\"code\":\"" + status + "\",\"storeId\":7}]}";
        Answer answer = ask();
        assertThat(answer.state()).isEqualTo(State.DECIDED);
        assertThat(answer.dropped()).isEqualTo(1);
        assertThat(((Rejected) answer.outcome()).reasons()).singleElement().satisfies(reason -> assertThat(reason.code()).isEqualTo(status));
    }

    @Test
    @DisplayName("PENDING is an answer, but no outcome")
    void pending() {
        body = "{\"status\":\"PENDING\",\"checkoutId\":" + ID + ",\"orders\":[],\"reasons\":[]}";
        assertThat(ask()).isEqualTo(Answer.PENDING);
        assertThat(registry.find("cart.facts.unknown").counters()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{}", "{\"status\":\"ZQNEW\",\"checkoutId\":" + ID + "}", "{\"status\":null}", "{\"status\":3}",
            "{\"status\":\"placed\",\"checkoutId\":" + ID + ",\"orders\":[" + ORDER + "]}",
            "{\"status\":\"PLACED\",\"checkoutId\":" + ID + ",\"orders\":[]}", "{\"status\":\"PLACED\",\"checkoutId\":" + ID + "}",
            "{\"status\":\"PLACED\",\"orders\":[" + ORDER + "]}", "{\"status\":\"PLACED\",\"checkoutId\":\"ZQ\",\"orders\":[" + ORDER + "]}",
            "{\"status\":\"REJECTED\",\"reasons\":[]}", "{\"status\":\"REJECTED\",\"checkoutId\":null,\"reasons\":[]}",
            "{\"status\":\"REJECTED\",\"checkoutId\":\"ZQ\",\"reasons\":[]}",
            "{\"status\":\"REJECTED\",\"checkoutId\":" + ID + ",\"reasons\":[{\"code\":\"CONTENT_MISMATCH\"}]}"})
    @DisplayName("an answer that is not clear says nothing; it is counted, and nothing of it is logged")
    void notClear(String answer, CapturedOutput output) {
        body = answer;
        assertThat(ask()).isEqualTo(Answer.NONE);
        assertThat(unknown("UNREADABLE_ANSWER")).isEqualTo(1);
        assertThat(output).contains("UNREADABLE_ANSWER").doesNotContain("ZQ");
    }

    @ParameterizedTest
    @CsvSource({"400,FAILED", "401,REFUSED", "403,REFUSED", "404,FAILED", "500,FAILED", "503,FAILED", "204,FAILED"})
    @DisplayName("any other status says nothing, whatever its body is")
    void otherStatus(int other, String reason) {
        status = other;
        body = other == 204 ? "" : "{\"status\":\"EXPIRED\",\"checkoutId\":" + ID + ",\"orders\":[],\"reasons\":[]}";
        assertThat(ask()).isEqualTo(Answer.NONE);
        assertThat(unknown(reason)).isEqualTo(1);
    }

    @Test
    @DisplayName("no answer in time, no service token, nobody there: nothing is known")
    void noAnswer() {
        hangs = true;
        long start = System.nanoTime();
        assertThat(client.expire(key, Duration.ofMillis(700))).isEqualTo(Answer.NONE);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(unknown("NO_ANSWER_IN_TIME")).isEqualTo(1);
        end.countDown();
        server.stop(0);
        assertThat(ask()).isEqualTo(Answer.NONE);
        assertThat(unknown("NOT_REACHABLE")).isEqualTo(1);
    }

    @Test
    @DisplayName("without a service token nothing is sent")
    void noToken() {
        tokenStatus = 500;
        assertThat(ask()).isEqualTo(Answer.NONE);
        assertThat(seen).isNull();
        assertThat(unknown("NO_TOKEN")).isEqualTo(1);
    }
}
