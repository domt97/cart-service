package com.dotran.oms.cart.domain.exception;

/** Why a call on the cart is refused. The names are the codes of the API: renaming one is BREAKING. */
public enum Refusal {
    /** The page was loaded for another user than the token's; nothing was written. */
    SIGNED_IN_USER_CHANGED,
    /** The store does not sell this item: unknown, removed, of another product, or not on sale. */
    ITEM_NOT_FOUND,
    LINE_NOT_FOUND,
    /** Item 101 (BR-CRT-07). */
    CART_FULL,
    /** Store 11 (BR-CRT-07). */
    CART_STORES_FULL,
    /** The key was used for another add. */
    IDEMPOTENCY_KEY_REUSED,
    /** The cart is not the one the page shows; nothing was removed or ordered. */
    CART_CHANGED,
    /** An order is being placed from this cart (BR-CRT-04); nothing was written. */
    CHECKOUT_IN_PROGRESS,
    /** Checkouts are switched off. */
    CHECKOUT_NOT_OPEN,
    /** This cart is being ordered already, with other delivery data; those of the first request count. */
    CHECKOUT_CONTENT_CHANGED,
    /** A store or an item cannot be ordered now (BR-CRT-03). */
    CHECKOUT_BLOCKED,
    /** The current price of an item is not known; nothing was ordered. */
    PRICE_UNKNOWN,
    /** The prices are not the ones the page showed (BR-CRT-08); nothing was ordered. */
    PRICES_CHANGED,
    /** stores-service could not say whether the item exists; nothing was written. */
    STORE_UNAVAILABLE,
    /** Another write won twice in a row, or the database is busy: repeating the call is safe. */
    CART_BUSY
}
