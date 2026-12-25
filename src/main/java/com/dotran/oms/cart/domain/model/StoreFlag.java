package com.dotran.oms.cart.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** What is wrong with a store of the cart. The names are the API's codes: renaming one is BREAKING. */
@Getter
@RequiredArgsConstructor
public enum StoreFlag {
    MERCHANT_SUSPENDED(true),
    STORE_INACTIVE(true),
    STORE_CLOSED(true),
    /** stores-service did not say. */
    STORE_UNKNOWN(false);

    private final boolean blocking;
}
