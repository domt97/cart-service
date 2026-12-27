package com.dotran.oms.cart.infrastructure.client;

import com.dotran.oms.cart.domain.model.CheckoutKey;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.UUID;

/** {@code by-key/expire} of order-service (workspace integration.md, <i>The checkout</i>). */
final class ExpireCheckoutMessage {

    private ExpireCheckoutMessage() {
    }

    static String path(CheckoutKey key) {
        return "/internal/v1/order/customers/" + key.customerId().getValue() + "/checkouts/by-key/expire";
    }

    record Request(UUID cartId, long cartVersion) {
    }

    /** Raw nodes, as in the replies: {@code CheckoutOutcomeReader} decides what can be used. */
    record Response(JsonNode status, JsonNode checkoutId, JsonNode orders, JsonNode reasons) {
    }
}
