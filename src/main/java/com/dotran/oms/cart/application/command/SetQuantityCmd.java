package com.dotran.oms.cart.application.command;

import com.dotran.oms.cart.domain.model.NoteChange;
import com.dotran.oms.cart.domain.model.Quantity;
import com.dotran.oms.core.domain.id.CustomerId;

import java.util.UUID;

public record SetQuantityCmd(CustomerId customerId, CustomerId expectedUser, UUID lineId, Quantity quantity, NoteChange note) {
}
