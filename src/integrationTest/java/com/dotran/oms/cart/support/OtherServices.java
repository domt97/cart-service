package com.dotran.oms.cart.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Stands in for stores-service ({@code cart-items}) and for the identity provider's token endpoint. */
public final class OtherServices {

    public static final String SERVICE_TOKEN = "ZQSERVICETOKEN";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final Map<String, Sold> sold = new ConcurrentHashMap<>();
    public final AtomicInteger storeCalls = new AtomicInteger();
    private volatile boolean storesDown;
    private volatile Runnable beforeStoresAnswer = () -> { };

    private record Sold(TestItem item, BigDecimal price) {
    }

    OtherServices() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/token", exchange -> answer(exchange, 200, JSON.createObjectNode()
                .put("access_token", SERVICE_TOKEN).put("expires_in", 300)));
        server.createContext("/internal/v1/store/cart-items", this::cartItems);
        server.start();
    }

    String url() {
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
    }

    void reset() {
        sold.clear();
        storeCalls.set(0);
        storesDown = false;
        beforeStoresAnswer = () -> { };
    }

    /** From now on the store sells the item at this price. */
    public TestItem sell(TestItem item, String price) {
        sold.put(item.storeId() + "/" + item.sku(), new Sold(item, new BigDecimal(price)));
        return item;
    }

    public void storesDown(boolean down) {
        storesDown = down;
    }

    public void beforeStoresAnswer(Runnable work) {
        beforeStoresAnswer = work;
    }

    private void cartItems(HttpExchange exchange) throws IOException {
        storeCalls.incrementAndGet();
        JsonNode request = JSON.readTree(exchange.getRequestBody());
        beforeStoresAnswer.run();
        if (storesDown || !("Bearer " + SERVICE_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            answer(exchange, 500, JSON.createObjectNode());
            return;
        }
        ObjectNode response = JSON.createObjectNode();
        ArrayNode stores = response.putArray("stores");
        for (JsonNode store : request.get("stores")) {
            ObjectNode answer = stores.addObject().put("storeId", store.get("storeId").asText()).put("found", true)
                    .put("name", "ZQSTORE").put("merchantStatus", "ACTIVE").put("currency", "VND").put("open", true);
            answer.putArray("reasons");
            ArrayNode skus = answer.putArray("skus");
            for (JsonNode sku : store.get("skus")) {
                Sold it = sold.get(store.get("storeId").asText() + "/" + sku.asText());
                ObjectNode fact = skus.addObject().put("sku", sku.asText()).put("found", it != null);
                if (it != null) {
                    fact.put("productId", it.item().productId().toString()).put("productName", "ZQPRODUCT")
                            .put("skuName", "Large").put("thumbnailUrl", "https://img/ZQPHOTO").put("price", it.price())
                            .put("currency", "VND").put("status", "ACTIVE").put("productStatus", "ACTIVE");
                }
            }
        }
        answer(exchange, 200, response);
    }

    private static void answer(HttpExchange exchange, int status, JsonNode body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
