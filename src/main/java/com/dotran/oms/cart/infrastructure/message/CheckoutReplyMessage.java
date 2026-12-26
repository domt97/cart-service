package com.dotran.oms.cart.infrastructure.message;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@code CheckoutPlaced} and {@code CheckoutRejected} (workspace contracts/events), as far as the cart needs them. Raw nodes: Jackson
 * would turn 3.7 into 3, and its message about a wrong type quotes the value.
 */
record CheckoutReplyMessage(JsonNode eventId, JsonNode eventType, JsonNode customerId, JsonNode cartId, JsonNode cartVersion,
                            JsonNode checkoutId, JsonNode orders, JsonNode reasons) {
}
