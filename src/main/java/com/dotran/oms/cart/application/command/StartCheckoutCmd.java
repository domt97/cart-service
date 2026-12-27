package com.dotran.oms.cart.application.command;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.dotran.oms.cart.domain.model.Delivery;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.Map;
import java.util.UUID;

/**
 * @param key          the customer, and the cart and version the page shows
 * @param pricesDigest of the page; null when it showed none
 * @param quotes       the delivery quote the page shows for each store
 */
public record StartCheckoutCmd(CheckoutKey key, CustomerId expectedUser, String pricesDigest, Delivery delivery, Map<StoreId, UUID> quotes) {

    public StartCheckoutCmd {
        quotes = Map.copyOf(quotes);
    }
}
