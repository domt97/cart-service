package com.dotran.oms.cart.application.command;

import com.dotran.oms.cart.domain.model.Item;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.core.domain.id.CustomerId;

import java.util.UUID;

/** @param expectedUser the user the page was loaded for */
public record AddLineCmd(CustomerId customerId, CustomerId expectedUser, UUID idempotencyKey, Item item, Quantity quantity) {
}
