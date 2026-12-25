package com.dotran.oms.cart.application.command;

import com.dotran.oms.core.domain.id.CartId;
import com.dotran.oms.core.domain.id.CustomerId;

/** @param cartId the cart and version the page shows */
public record ClearCartCmd(CustomerId customerId, CustomerId expectedUser, CartId cartId, long version) {
}
