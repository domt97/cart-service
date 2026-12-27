package com.dotran.oms.cart.support;

import com.jayway.jsonpath.JsonPath;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

/** A signed-in customer calling the real server with a real token. */
public final class CartClient {

    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();

    public final UUID id;
    public final String token;
    private final String url;

    CartClient(UUID id, String token, int port) {
        this.id = id;
        this.token = token;
        this.url = "http://localhost:" + port + "/v1/cart/me";
    }

    public Answer page() {
        return send(request("").GET());
    }

    public Answer summary() {
        return send(request("/summary").GET());
    }

    public Answer add(TestItem item, int quantity) {
        return add(item, quantity, UUID.randomUUID());
    }

    public Answer add(TestItem item, int quantity, UUID key) {
        return send(request("/lines").header("Idempotency-Key", key.toString()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"merchantId\":\"" + item.merchantId() + "\",\"storeId\":\""
                        + item.storeId() + "\",\"productId\":\"" + item.productId() + "\",\"sku\":\"" + item.sku()
                        + "\",\"quantity\":" + quantity + "}")));
    }

    public Answer set(String lineId, int quantity) {
        return send(request("/lines/" + lineId).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"quantity\":" + quantity + "}")));
    }

    /** @param note as JSON */
    public Answer set(String lineId, int quantity, String note) {
        return send(request("/lines/" + lineId).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"quantity\":" + quantity + ",\"note\":" + note + "}")));
    }

    public Answer remove(String lineId) {
        return send(request("/lines/" + lineId).DELETE());
    }

    public Answer clear(String cartId, long version) {
        return send(request("/clear").header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                "{\"cartId\":\"" + cartId + "\",\"version\":" + version + "}")));
    }

    public Answer order(String body) {
        return send(request("/checkout").header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    public Answer checkout() {
        return send(request("/checkout").GET());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token).header("X-Expected-User", id.toString());
    }

    private static Answer send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), response.body(), response.headers().firstValue("Retry-After").orElse(null));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public record Answer(int status, String body, String retryAfter) {

        public <T> T get(String field) {
            return JsonPath.read(body, "$." + field);
        }

        public String code() {
            return get("code");
        }

        /** "version/itemCount/lineCount" */
        public String counts() {
            return get("version") + "/" + get("itemCount") + "/" + get("lineCount");
        }
    }
}
