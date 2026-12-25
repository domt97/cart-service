package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.application.client.StoreFactsClient;
import com.dotran.oms.cart.application.dto.StoreFacts;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.core.domain.id.StoreId;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads stores-service's answer as facts. A store or item without a field that is always set is left out, as one that is
 * missing: nothing is known about it, and that is never "not found".
 */
class StoresCartItemsClient implements StoreFactsClient {

    static final String PATH = "/internal/v1/store/cart-items";

    private final InternalCalls stores;

    StoresCartItemsClient(InternalCalls stores) {
        this.stores = stores;
    }

    @Override
    public Optional<Map<StoreId, StoreFacts>> factsOf(List<StoreItems> items, Duration timeLeft) {
        CartItemsMessage.Request request = new CartItemsMessage.Request(items.stream()
                .map(store -> new CartItemsMessage.Request.Store(store.merchantId().getValue(), store.storeId().getValue(),
                        store.skus().stream().map(SkuCode::value).toList())).toList());
        Optional<Map<StoreId, StoreFacts>> facts =
                stores.post(PATH, request, CartItemsMessage.Response.class, timeLeft).map(StoresCartItemsClient::facts);
        if (facts.isPresent() && !items.stream().allMatch(asked -> answered(asked, facts.get().get(asked.storeId())))) {
            stores.incomplete();
        }
        return facts;
    }

    private static boolean answered(StoreItems asked, StoreFacts store) {
        return store != null && (!store.found()
                || asked.skus().stream().allMatch(sku -> store.skus().containsKey(sku.value())));
    }

    private static Map<StoreId, StoreFacts> facts(CartItemsMessage.Response response) {
        Map<StoreId, StoreFacts> facts = new HashMap<>();
        for (CartItemsMessage.Response.Store store : orEmpty(response.stores())) {
            if (store != null && store.storeId() != null && isComplete(store.found(), store.name(), store.merchantStatus(),
                    store.open())) {
                facts.put(StoreId.of(store.storeId()), new StoreFacts(store.found(), store.name(), store.merchantStatus(),
                        store.currency(), store.open(), orEmpty(store.reasons()), skus(orEmpty(store.skus()))));
            }
        }
        return facts;
    }

    private static Map<String, StoreFacts.SkuFacts> skus(List<CartItemsMessage.Response.Sku> skus) {
        Map<String, StoreFacts.SkuFacts> facts = new HashMap<>();
        for (CartItemsMessage.Response.Sku sku : skus) {
            if (sku != null && sku.sku() != null && isComplete(sku.found(), sku.productId(), sku.productName(), sku.status(),
                    sku.productStatus())) {
                facts.put(sku.sku(), new StoreFacts.SkuFacts(sku.found(), sku.productId(), sku.productName(), sku.skuName(),
                        sku.thumbnailUrl(), sku.price(), sku.currency(), sku.status(), sku.productStatus()));
            }
        }
        return facts;
    }

    /** It says whether it was found and, if so, all that a found one always has. */
    private static boolean isComplete(Boolean found, Object... always) {
        return found != null && (!found || Stream.of(always).allMatch(Objects::nonNull));
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }
}
