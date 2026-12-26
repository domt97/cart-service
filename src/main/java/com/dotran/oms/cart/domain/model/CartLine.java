package com.dotran.oms.cart.domain.model;

import java.util.UUID;

/**
 * One item of a cart. The id is the line's own; it stays the same while the quantity changes.
 *
 * @param note null without one
 */
public record CartLine(UUID id, Item item, Quantity quantity, ItemSnapshot snapshot, Note note) {
}
