package com.dotran.oms.cart.infrastructure.checkout;

import com.dotran.oms.cart.domain.exception.InvalidFieldException;
import com.dotran.oms.cart.domain.model.CheckoutOutcome;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Placed;
import com.dotran.oms.cart.domain.model.CheckoutOutcome.Rejected;
import com.dotran.oms.cart.domain.model.PlacedOrder;
import com.dotran.oms.cart.domain.model.RejectionReason;
import com.dotran.oms.cart.domain.model.RejectionReason.DeliveryFee;
import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.logging.LogSanitizer;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

/**
 * order-service's outcome of a checkout → the domain. The orders are strict: the customer sees them. The reasons are not: a refusal
 * counts whatever they look like, or one bad detail in a final answer would keep the cart locked for ever.
 */
@UtilityClass
public class CheckoutOutcomeReader {

    private static final String CONTENT_MISMATCH = "CONTENT_MISMATCH";

    /** @param dropped details of the reasons that could not be read and are left out */
    public record Read(CheckoutOutcome outcome, int dropped) {
    }

    public static Read placed(UUID checkoutId, JsonNode orders) {
        if (orders == null || !orders.isArray() || orders.isEmpty() || orders.size() > Placed.MAX_ORDERS) {
            throw new InvalidCheckoutOutcomeException("orders");
        }
        List<PlacedOrder> read = new ArrayList<>();
        for (JsonNode order : orders) {
            OrderId orderId = OrderId.of(uuid(order.get("orderId"), "orders.orderId"));
            MerchantId merchantId = MerchantId.of(uuid(order.get("merchantId"), "orders.merchantId"));
            StoreId storeId = StoreId.of(uuid(order.get("storeId"), "orders.storeId"));
            try {
                read.add(new PlacedOrder(orderId, merchantId, storeId, text(order.get("orderNumber"))));
            } catch (IllegalArgumentException e) {
                throw new InvalidCheckoutOutcomeException("orders.orderNumber");
            }
        }
        return new Read(new Placed(checkoutId, read), 0);
    }

    /**
     * This refusal says only that order-service holds other content under the key, not how that checkout ends. The {@code checkoutId} is
     * left out only then; the code is looked at too, in case that ever changes.
     */
    public static boolean isNoOutcome(JsonNode checkoutId, JsonNode reasons) {
        return checkoutId == null || checkoutId.isNull() || reasons != null && StreamSupport.stream(reasons.spliterator(), false)
                .anyMatch(reason -> CONTENT_MISMATCH.equals(text(reason.get("code"))));
    }

    public static Read rejected(UUID checkoutId, JsonNode reasons) {
        List<RejectionReason> read = new ArrayList<>();
        int dropped = 0;
        if (reasons == null || !reasons.isArray() || reasons.isEmpty()) {
            return new Read(new Rejected(checkoutId, read), 1);
        }
        for (JsonNode reason : reasons) {
            StoreId storeId = null;
            SkuCode sku = null;
            DeliveryFee fee = null;
            if (reason.hasNonNull("storeId")) {
                String text = text(reason.get("storeId"));
                storeId = LogSanitizer.isUuid(text) ? StoreId.of(UUID.fromString(text)) : null;
                dropped += storeId == null ? 1 : 0;
            }
            if (reason.hasNonNull("sku")) {
                sku = sku(reason.get("sku"));
                dropped += sku == null ? 1 : 0;
            }
            if (reason.hasNonNull("deliveryFee")) {
                fee = fee(reason.get("deliveryFee"));
                dropped += fee == null ? 1 : 0;
            }
            try {
                read.add(new RejectionReason(storeId, sku, text(reason.get("code")), fee));
            } catch (IllegalArgumentException e) {
                dropped++; // without a code it explains nothing
            }
        }
        return new Read(new Rejected(checkoutId, read), dropped);
    }

    private static SkuCode sku(JsonNode sku) {
        try {
            return new SkuCode(text(sku));
        } catch (InvalidFieldException e) {
            return null;
        }
    }

    private static DeliveryFee fee(JsonNode fee) {
        JsonNode amount = fee.get("amount");
        try {
            return new DeliveryFee(amount != null && amount.isNumber() ? amount.decimalValue() : null, text(fee.get("currency")));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** @throws InvalidCheckoutOutcomeException when it is missing or not a UUID in its usual form */
    public static UUID uuid(JsonNode value, String field) {
        String text = text(value);
        if (!LogSanitizer.isUuid(text)) {
            throw new InvalidCheckoutOutcomeException(field);
        }
        return UUID.fromString(text);
    }

    /** @throws InvalidCheckoutOutcomeException when it is missing, negative or not a whole number */
    public static long version(JsonNode value, String field) {
        try {
            long version = value != null && value.isNumber() ? value.decimalValue().longValueExact() : -1;
            if (version >= 0) {
                return version;
            }
        } catch (ArithmeticException | NumberFormatException e) {
            // 3.7, 1e30 or NaN
        }
        throw new InvalidCheckoutOutcomeException(field);
    }

    /** Null when it is missing or not a text. */
    public static String text(JsonNode value) {
        return value != null && value.isTextual() ? value.textValue() : null;
    }
}
