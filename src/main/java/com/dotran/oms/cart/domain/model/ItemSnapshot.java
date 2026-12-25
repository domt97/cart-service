package com.dotran.oms.cart.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * An item as it was when it was last added. Two prices that differ only in trailing zeros are equal.
 *
 * @param skuName      may be null, as in the catalog
 * @param thumbnailUrl may be null
 */
public record ItemSnapshot(String storeName, String productName, String skuName, String thumbnailUrl, BigDecimal price,
                           String currency) {

    private static final int NAME_LENGTH = 255;
    private static final int PRICE_SCALE = 2;
    private static final int PRICE_WHOLE_DIGITS = 16;

    /** @throws IllegalArgumentException without a store name, a product name, a currency or a price, or with one too big to save */
    public ItemSnapshot {
        if (!isName(storeName) || !isName(productName) || skuName != null && !isName(skuName)
                || thumbnailUrl != null && !Texts.storable(thumbnailUrl, Integer.MAX_VALUE)
                || currency == null || currency.length() != 3 || !Texts.storable(currency, 3) || price == null) {
            throw new IllegalArgumentException("not a complete item");
        }
        BigDecimal exact = price.stripTrailingZeros();
        // Before setScale: 1E+999999999 would become a number of a billion digits.
        if (exact.signum() < 0 || exact.scale() > PRICE_SCALE
                || (long) exact.precision() - exact.scale() > PRICE_WHOLE_DIGITS) {
            throw new IllegalArgumentException("not a price");
        }
        price = exact.setScale(PRICE_SCALE, RoundingMode.UNNECESSARY);
    }

    private static boolean isName(String text) {
        return text != null && Texts.storable(text, NAME_LENGTH);
    }

    @Override
    public String toString() {
        return "ItemSnapshot[redacted]";
    }
}
