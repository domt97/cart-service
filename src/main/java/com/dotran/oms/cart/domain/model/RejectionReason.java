package com.dotran.oms.cart.domain.model;

import com.dotran.oms.core.domain.id.StoreId;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Why a checkout was refused: about the whole of it, one store, or one item of a store.
 *
 * @param storeId     null when it is about the whole checkout
 * @param sku         null when it is not about one item; its text form shows no code
 * @param code        kept as it came, also one this version does not know
 * @param deliveryFee the store's new fee, when that is the reason (BR-PRC-03)
 */
public record RejectionReason(StoreId storeId, SkuCode sku, String code, DeliveryFee deliveryFee) {

    /** Those of CheckoutRejected (workspace contracts/events). CONTENT_MISMATCH is not among them: it is no outcome. */
    private static final Set<String> KNOWN = Set.of("STORE_INACTIVE", "STORE_CLOSED", "MERCHANT_SUSPENDED", "DAILY_CAP_REACHED",
            "PRODUCT_INACTIVE", "UNKNOWN_SKU", "CURRENCY_MISMATCH", "INSUFFICIENT_STOCK", "NOT_ORDERABLE", "RESERVE_TIMEOUT",
            "RESERVE_FAILED", "DELIVERY_UNAVAILABLE", "DELIVERY_FEE_CHANGED", "STORE_UNAVAILABLE", "STALE", "EXPIRED",
            "INVALID_REQUEST");
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,49}");

    public RejectionReason {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("not a code");
        }
    }

    public boolean isKnown() {
        return KNOWN.contains(code);
    }

    public record DeliveryFee(BigDecimal amount, String currency) {

        private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
        private static final int SCALE = 2;
        private static final int WHOLE_DIGITS = 16;

        public DeliveryFee {
            if (amount == null || currency == null || !CURRENCY.matcher(currency).matches()) {
                throw new IllegalArgumentException("not a fee");
            }
            BigDecimal exact = amount.stripTrailingZeros();
            // Before setScale: 1E+999999999 would become a number of a billion digits.
            if (exact.signum() < 0 || exact.scale() > SCALE || (long) exact.precision() - exact.scale() > WHOLE_DIGITS) {
                throw new IllegalArgumentException("not a fee");
            }
            amount = exact.setScale(SCALE, RoundingMode.UNNECESSARY);
        }
    }
}
