package com.dotran.oms.cart.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** What is wrong with a line of the cart. The names are the API's codes: renaming one is BREAKING. */
@Getter
@RequiredArgsConstructor
public enum LineFlag {
    /** Removed, now of another product, without a stock record, or its store was not found. */
    UNKNOWN_SKU(true),
    PRODUCT_INACTIVE(true),
    CURRENCY_MISMATCH(true),
    /** The stock record is inactive. */
    NOT_ORDERABLE(true),
    INSUFFICIENT_STOCK(true),
    PRICE_CHANGED(false),
    /** stores-service did not say, or the item has no usable price. */
    PRICE_UNKNOWN(false),
    /** inventory-service did not say. */
    STOCK_UNKNOWN(false);

    private final boolean blocking;
}
