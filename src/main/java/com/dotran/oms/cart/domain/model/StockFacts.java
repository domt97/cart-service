package com.dotran.oms.cart.domain.model;

import java.util.UUID;

/**
 * What inventory-service says about one item, indicative (BR-CRT-03).
 *
 * @param found     false: no stock record of this merchant, store and code; the other facts mean nothing
 * @param orderable the record is active
 * @param available 0..99, never the exact number above
 */
public record StockFacts(boolean found, UUID productId, boolean orderable, int available) {
}
