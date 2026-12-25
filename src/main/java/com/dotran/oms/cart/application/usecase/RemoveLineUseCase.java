package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.command.RemoveLineCmd;
import com.dotran.oms.cart.application.dto.CartSummary;

public interface RemoveLineUseCase {

    CartSummary remove(RemoveLineCmd cmd);
}
