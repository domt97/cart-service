package com.dotran.oms.cart.infrastructure.rest.dto;

import com.dotran.oms.cart.application.dto.StoredCheckout;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A checkout. It never repeats the delivery data. {@code cartId}, {@code version} and {@code status} are null without one;
 * {@code customerId} is always there.
 */
public record CheckoutResponse(
        @Schema(description = "Whose answer this is: drop the answer when it is not the signed-in customer")
        UUID customerId,
        UUID cartId,
        Long version,
        StoredCheckout.Status status,
        List<Order> orders,
        List<Reason> reasons,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Only in the answer to POST: an earlier request had started this checkout, and its delivery data count")
        Boolean repeated) {

    public record Order(UUID orderId, UUID merchantId, UUID storeId, String orderNumber) {

        @Override
        public String toString() {
            return "Order[redacted]";
        }
    }

    /** Only {@code code} is always there. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Reason(UUID storeId, String sku, String code, Fee deliveryFee) {

        @Override
        public String toString() {
            return "Reason[redacted]";
        }
    }

    public record Fee(BigDecimal amount, String currency) {
    }

    @Override
    public String toString() {
        return "CheckoutResponse[redacted]";
    }
}
