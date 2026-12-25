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
 * POST calls to the {@code /internal} paths of one other service, with this service's own token. A call never throws, is
 * never repeated, and lasts no longer than the caller's time as a whole: the JDK client is used because a cancelled call
 * ends also in the middle of a body (RestClient bounds only each read). At most {@link #MAX_CALLS} at once and no waiting
 * for more, so a service that hangs cannot take all request threads. Logs the reason and the status only, never a body, a
 * header or a message.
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

    /** The answer, or empty when there is no usable one. @param timeLeft for the token and the call together */
    <T> Optional<T> post(String path, Object body, Class<T> type, Duration timeLeft) {
        long deadline = System.nanoTime() + timeLeft.toNanos();
        Optional<String> token = serviceToken.token(timeLeft);
        if (token.isEmpty()) {
            return unknown(Unknown.NO_TOKEN, null);
        }
        Duration left = Duration.ofNanos(deadline - System.nanoTime());
        if (left.toMillis() < 1) {
            return unknown(Unknown.NO_ANSWER_IN_TIME, null);
        }
        if (!permits.tryAcquire()) {
            return unknown(Unknown.TOO_MANY_CALLS, null);
        }
        try {
            return send(path, JSON.writeValueAsBytes(body), type, token.get(), left);
        } catch (IOException e) {
            throw new IllegalStateException("A request that cannot be written"); // a fault here; no message, it may quote
        } finally {
            permits.release();
        }
    }

    /** The answer could be read but lacks something that was asked. */
    void incomplete() {
        unknown(Unknown.INCOMPLETE_ANSWER, 200);
    }

    private <T> Optional<T> send(String path, byte[] body, Class<T> type, String token, Duration left) {
        HttpRequest.Builder request = HttpRequest.newBuilder(baseUrl.resolve(path)).timeout(left)
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body));
        String requestId = MDC.get(MdcKeys.REQUEST_ID);
        if (LogSanitizer.isValidRequestId(requestId)) {
            request.header(RequestIdFilter.HEADER, requestId);
        }
        // Cancel this very future on a timeout: cancelling one derived from it would not stop the exchange.
        CompletableFuture<HttpResponse<byte[]>> call = http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        try {
            HttpResponse<byte[]> answer = call.get(left.toMillis(), TimeUnit.MILLISECONDS);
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
            call.cancel(true);
            return unknown(Unknown.NO_ANSWER_IN_TIME, null);
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            return unknown(Unknown.INTERRUPTED, null);
        } catch (ExecutionException e) {
            boolean late = e.getCause() instanceof HttpTimeoutException
                    && !(e.getCause() instanceof HttpConnectTimeoutException);
            return unknown(late ? Unknown.NO_ANSWER_IN_TIME : Unknown.NOT_REACHABLE, null);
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
