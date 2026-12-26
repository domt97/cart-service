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
    /** The cart is not the one the page shows; nothing was removed. */
    CART_CHANGED,
    /** An order is being placed from this cart (BR-CRT-04); nothing was written. */
    CHECKOUT_IN_PROGRESS,
    /** stores-service could not say whether the item exists; nothing was written. */
    STORE_UNAVAILABLE,
    /** Another write won twice in a row, or the database is busy: repeating the call is safe. */
    CART_BUSY
}
