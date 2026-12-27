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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Stands in for stores-service ({@code cart-items}), inventory-service ({@code availability}), order-service ({@code by-key/expire}) and for the identity provider's token endpoint. */
public final class OtherServices {

    public static final String SERVICE_TOKEN = "ZQSERVICETOKEN";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final Map<String, Sold> sold = new ConcurrentHashMap<>();
    public final AtomicInteger storeCalls = new AtomicInteger();
    public final AtomicInteger stockCalls = new AtomicInteger();
    private final Map<String, Integer> stock = new ConcurrentHashMap<>();
    private volatile boolean storesDown;
    private volatile boolean inventoryDown;
    private volatile Runnable beforeStoresAnswer = () -> { };
    /** What order-service was asked: the customer in the path, then the body. */
    public final List<String> asked = new CopyOnWriteArrayList<>();
    private volatile Function<JsonNode, JsonNode> orderAnswer = key -> null;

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
        server.createContext("/internal/v1/inventory/availability", this::availability);
        server.createContext("/internal/v1/order/customers/", this::expire);
        server.start();
    }

    String url() {
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
    }

    void reset() {
        sold.clear();
        storeCalls.set(0);
        stockCalls.set(0);
        stock.clear();
        storesDown = false;
        inventoryDown = false;
        beforeStoresAnswer = () -> { };
        asked.clear();
        orderAnswer = key -> null;
    }

    /** Asked with the key; null: 503. */
    public void orderAnswers(Function<JsonNode, JsonNode> answer) {
        orderAnswer = answer;
    }

    private void expire(HttpExchange exchange) throws IOException {
        JsonNode key = JSON.readTree(exchange.getRequestBody());
        asked.add(exchange.getRequestURI().getPath().split("/")[5] + " " + key.get("cartId").asText() + " " + key.get("cartVersion"));
        boolean allowed = ("Bearer " + SERVICE_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                && exchange.getRequestURI().getPath().endsWith("/checkouts/by-key/expire");
        JsonNode answer = allowed ? orderAnswer.apply(key) : null;
        answer(exchange, answer == null ? 503 : 200, answer == null ? JSON.createObjectNode() : answer);
    }

    /** From now on the store sells the item at this price. */
    public TestItem sell(TestItem item, String price) {
        sold.put(item.storeId() + "/" + item.sku(), new Sold(item, new BigDecimal(price)));
        return item;
    }

    /** Without it a sold item has 99. */
    public void stock(TestItem item, int available) {
        stock.put(item.storeId() + "/" + item.sku(), available);
    }

    public void inventoryDown(boolean down) {
        inventoryDown = down;
    }

    /** The item, when the caller names its merchant too. */
    private Sold sold(JsonNode store, JsonNode sku) {
        Sold it = sold.get(store.get("storeId").asText() + "/" + sku.asText());
        return it != null && it.item().merchantId().toString().equals(store.get("merchantId").asText()) ? it : null;
    }

    private void availability(HttpExchange exchange) throws IOException {
        stockCalls.incrementAndGet();
        JsonNode request = JSON.readTree(exchange.getRequestBody());
        if (inventoryDown || !("Bearer " + SERVICE_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            answer(exchange, 503, JSON.createObjectNode());
            return;
        }
        ObjectNode response = JSON.createObjectNode();
        ArrayNode stores = response.putArray("stores");
        for (JsonNode store : request.get("stores")) {
            ArrayNode skus = stores.addObject().put("merchantId", store.get("merchantId").asText())
                    .put("storeId", store.get("storeId").asText()).putArray("skus");
            for (JsonNode sku : store.get("skus")) {
                Sold it = sold(store, sku);
                ObjectNode fact = skus.addObject().put("sku", sku.asText()).put("found", it != null);
                if (it != null) {
                    fact.put("productId", it.item().productId().toString()).put("orderable", true)
                            .put("available", stock.getOrDefault(it.item().storeId() + "/" + sku.asText(), 99));
                }
            }
        }
        answer(exchange, 200, response);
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
                Sold it = sold(store, sku);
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
