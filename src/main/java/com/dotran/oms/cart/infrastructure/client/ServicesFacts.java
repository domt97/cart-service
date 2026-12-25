package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.client.CartFactsClient;
import com.dotran.oms.cart.application.client.StoreFactsClient;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.domain.model.CartFacts;
import com.dotran.oms.cart.domain.model.StockFacts;
import com.dotran.oms.cart.domain.model.StoreFacts;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.rest.client.ServiceTokenClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The calls of the add and of the cart page, inside one time limit that starts before the service token is fetched. */
class ServicesFacts implements StoreFactsClient, CartFactsClient {

    /** One call, also when there is more time left. */
    static final Duration CALL = Duration.ofMillis(1500);

    private final ServiceTokenClient serviceToken;
    private final InternalCalls stores;
    private final InternalCalls inventory;

    ServicesFacts(ServiceTokenClient serviceToken, InternalCalls stores, InternalCalls inventory) {
        this.serviceToken = serviceToken;
        this.stores = stores;
        this.inventory = inventory;
    }

    @Override
    public Optional<Map<StoreId, StoreFacts>> factsOf(List<StoreItems> items, Duration timeLeft) {
        long deadline = System.nanoTime() + timeLeft.toNanos();
        Optional<String> token = serviceToken.token(timeLeft);
        try (InternalCalls.Call<CartItemsMessage.Response> call = askStores(items, token, deadline)) {
            return storeFacts(items, call);
        }
    }

    @Override
    public CartFacts cartFactsOf(List<StoreItems> items, Duration timeLeft) {
        long deadline = System.nanoTime() + timeLeft.toNanos();
        Optional<String> token = serviceToken.token(timeLeft);
        // Both are sent before the first is waited for; whatever happens, both places are given back.
        try (InternalCalls.Call<CartItemsMessage.Response> store = askStores(items, token, deadline);
             InternalCalls.Call<AvailabilityMessage.Response> stock = token.isEmpty() ? inventory.withoutToken()
                     : inventory.start(AvailabilityMessage.PATH, ItemsRequest.of(items), AvailabilityMessage.Response.class,
                             token.get(), limit(deadline))) {
            return new CartFacts(storeFacts(items, store).orElse(Map.of()), stockFacts(items, stock).orElse(Map.of()));
        }
    }

    private InternalCalls.Call<CartItemsMessage.Response> askStores(List<StoreItems> items, Optional<String> token,
                                                                    long deadline) {
        return token.isEmpty() ? stores.withoutToken() : stores.start(CartItemsMessage.PATH, ItemsRequest.of(items),
                CartItemsMessage.Response.class, token.get(), limit(deadline));
    }

    private static Duration limit(long deadline) {
        Duration left = Duration.ofNanos(deadline - System.nanoTime());
        return left.compareTo(CALL) < 0 ? left : CALL;
    }

    private Optional<Map<StoreId, StoreFacts>> storeFacts(List<StoreItems> items,
                                                          InternalCalls.Call<CartItemsMessage.Response> call) {
        Optional<Map<StoreId, StoreFacts>> facts = call.answer().map(CartItemsMessage.Response::facts);
        if (facts.isPresent() && !items.stream().allMatch(asked -> {
            StoreFacts store = facts.get().get(asked.storeId());
            return store != null && (!store.found() || hasAll(asked, store.skus()));
        })) {
            stores.incomplete();
        }
        return facts;
    }

    private Optional<Map<StoreId, Map<String, StockFacts>>> stockFacts(List<StoreItems> items,
                                                                       InternalCalls.Call<AvailabilityMessage.Response> call) {
        Optional<Map<StoreId, Map<String, StockFacts>>> facts = call.answer().map(AvailabilityMessage.Response::facts);
        if (facts.isPresent()
                && !items.stream().allMatch(asked -> hasAll(asked, facts.get().getOrDefault(asked.storeId(), Map.of())))) {
            inventory.incomplete();
        }
        return facts;
    }

    private static boolean hasAll(StoreItems asked, Map<String, ?> bySku) {
        return asked.skus().stream().allMatch(sku -> bySku.containsKey(sku.value()));
    }
}
