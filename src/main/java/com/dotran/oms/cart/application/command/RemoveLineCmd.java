package com.dotran.oms.cart.application.command;

import com.dotran.oms.core.domain.id.CustomerId;

import java.util.UUID;

public record RemoveLineCmd(CustomerId customerId, CustomerId expectedUser, UUID lineId) {
}
