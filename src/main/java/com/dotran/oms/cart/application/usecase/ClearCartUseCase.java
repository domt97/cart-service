package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.command.ClearCartCmd;
import com.dotran.oms.cart.application.dto.CartSummary;

public interface ClearCartUseCase {

    CartSummary clear(ClearCartCmd cmd);
}
