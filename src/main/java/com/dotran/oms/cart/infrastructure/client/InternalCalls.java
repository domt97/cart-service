package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.infrastructure.metrics.CartMetrics;
import com.dotran.oms.cart.infrastructure.metrics.CartMetrics.Unknown;
import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.rest.client.ServiceTokenClient;
import com.dotran.oms.core.rest.logging.RequestIdFilter;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * POST calls to the {@code /internal} paths of one other service, with this service's own token. A call that fails
 * never throws, is never repeated, and lasts no longer than it was given as a whole: the JDK client is used because a cancelled call ends also
 * in the middle of a body (RestClient bounds only each read). At most {@link #MAX_CALLS} at once and no waiting for more, so
 * a service that hangs cannot take all request threads. Logs the reason and the status only, never a body, a header or a
 * message.
 */
@Slf4j
class InternalCalls {

    static final int MAX_CALLS = 16;

    /** Unknown fields are ignored: the other service may add some. */
    private static final ObjectMapper JSON =
            new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final String service;
    private final URI baseUrl;
    private final HttpClient http;
    private final ServiceTokenClient serviceToken;
    private final CartMetrics metrics;
    private final Semaphore permits = new Semaphore(MAX_CALLS);

    InternalCalls(String service, URI baseUrl, Duration connectTimeout, ServiceTokenClient serviceToken, CartMetrics metrics) {
        this.service = service;
        this.baseUrl = baseUrl;
        this.serviceToken = serviceToken;
        this.metrics = metrics;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).proxy(HttpClient.Builder.NO_PROXY) // the token goes nowhere else
                .connectTimeout(connectTimeout).build();
    }

    /**
     * Sends the call and does not wait. Close it in every case: that ends a call that is still running, and so gives its place back.
     *
     * @param timeLeft for this call; the answer is waited for until then, whenever {@link Call#answer} is asked
     */
    <T> Call<T> start(String path, Object body, Class<T> type, String token, Duration timeLeft) {
        if (timeLeft.toMillis() < 1) {
            return notSent(Unknown.NO_ANSWER_IN_TIME);
        }
        if (!permits.tryAcquire()) {
            return notSent(Unknown.TOO_MANY_CALLS);
        }
        CompletableFuture<HttpResponse<byte[]>> exchange;
        try {
            exchange = http.sendAsync(request(path, body, token, timeLeft), HttpResponse.BodyHandlers.ofByteArray());
        } catch (RuntimeException e) {
            permits.release();
            throw new IllegalStateException("A call that cannot be sent"); // a fault here; no cause, it may quote the token
        }
        // As soon as this call ends, not when its caller is done: that one may still wait for another service.
        exchange.whenComplete((answer, failure) -> permits.release());
        return new Call<>(exchange, type, token, System.nanoTime() + timeLeft.toNanos());
    }

    /** For a caller that has no service token: counts it. */
    <T> Call<T> withoutToken() {
        return notSent(Unknown.NO_TOKEN);
    }

    /** The answer could be read but lacks something that was asked. */
    void incomplete() {
        unknown(Unknown.INCOMPLETE_ANSWER, 200);
    }

    /** The answer cannot be used: this field is wrong. */
    void unreadable(String field) {
        unknown(Unknown.UNREADABLE_ANSWER, 200);
        log.warn("The answer of {} is wrong in: {}", service, field);
    }

    private <T> Call<T> notSent(Unknown reason) {
        unknown(reason, null);
        return new Call<>(null, null, null, 0);
    }

    private HttpRequest request(String path, Object body, String token, Duration timeLeft) {
        byte[] json;
        try {
            json = JSON.writeValueAsBytes(body);
        } catch (IOException e) {
            throw new IllegalStateException("A request that cannot be written"); // a fault here; no cause, it may quote
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(baseUrl.resolve(path)).timeout(timeLeft)
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(json));
        String requestId = MDC.get(MdcKeys.REQUEST_ID);
        if (LogSanitizer.isValidRequestId(requestId)) {
            request.header(RequestIdFilter.HEADER, requestId);
        }
        return request.build();
    }

    /** A call that was sent, or could not be. For one thread. */
    final class Call<T> implements AutoCloseable {

        /** The future {@code sendAsync} returned: cancelling one derived from it would not stop the exchange. Null: not sent. */
        private final CompletableFuture<HttpResponse<byte[]>> exchange;
        private final Class<T> type;
        private final String token;
        private final long deadline;

        private Call(CompletableFuture<HttpResponse<byte[]>> exchange, Class<T> type, String token, long deadline) {
            this.exchange = exchange;
            this.type = type;
            this.token = token;
            this.deadline = deadline;
        }

        /** Waits for the answer; empty when there is no usable one. Ask once. */
        Optional<T> answer() {
            if (exchange == null) {
                return Optional.empty();
            }
            try {
                HttpResponse<byte[]> answer = exchange.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                return switch (answer.statusCode()) {
                    case 200 -> read(answer.body(), type);
                    case 401 -> {
                        serviceToken.refused(token);
                        yield unknown(Unknown.REFUSED, 401);
                    }
                    case 403 -> unknown(Unknown.REFUSED, 403);
                    default -> unknown(Unknown.FAILED, answer.statusCode());
                };
            } catch (TimeoutException e) {
                return unknown(Unknown.NO_ANSWER_IN_TIME, null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return unknown(Unknown.INTERRUPTED, null);
            } catch (ExecutionException e) {
                boolean late = e.getCause() instanceof HttpTimeoutException
                        && !(e.getCause() instanceof HttpConnectTimeoutException);
                return unknown(late ? Unknown.NO_ANSWER_IN_TIME : Unknown.NOT_REACHABLE, null);
            }
        }

        @Override
        public void close() {
            if (exchange != null) {
                exchange.cancel(true);
            }
        }
    }

    private <T> Optional<T> read(byte[] body, Class<T> type) {
        try {
            T answer = JSON.readValue(body, type);
            return answer == null ? unknown(Unknown.UNREADABLE_ANSWER, 200) : Optional.of(answer);
        } catch (IOException e) {
            return unknown(Unknown.UNREADABLE_ANSWER, 200);
        }
    }

    private <T> Optional<T> unknown(Unknown reason, Integer status) {
        metrics.factsUnknown(service, reason);
        log.warn("No facts from {}: {}{}", service, reason, status == null ? "" : ", HTTP " + status);
        return Optional.empty();
    }
}
