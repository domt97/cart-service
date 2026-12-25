package com.dotran.oms.cart.application.client;

import com.dotran.oms.cart.domain.model.StoreFacts;
import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.core.domain.id.StoreId;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** stores-service, for the current facts of items. */
public interface StoreFactsClient {

    /**
     * One call for all stores, never repeated. A service that fails or is late never throws: empty means that the facts are
     * unknown.
     *
     * @param timeLeft for the whole call, the fetch of the service token included
     */
    Optional<Map<StoreId, StoreFacts>> factsOf(List<StoreItems> items, Duration timeLeft);
}
