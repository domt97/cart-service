package com.dotran.oms.cart.application.client;

import com.dotran.oms.cart.application.dto.StoreItems;
import com.dotran.oms.cart.domain.model.CartFacts;

import java.time.Duration;
import java.util.List;

/** stores-service and inventory-service, asked side by side for a whole cart. */
public interface CartFactsClient {

    /**
     * One call to each, never repeated. A service that fails or is late never throws: what is not known is left out.
     *
     * @param timeLeft for everything together, the fetch of the service token included
     */
    CartFacts cartFactsOf(List<StoreItems> items, Duration timeLeft);
}
