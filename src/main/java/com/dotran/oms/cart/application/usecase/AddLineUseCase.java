package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.command.AddLineCmd;
import com.dotran.oms.cart.application.dto.ChangedLine;

public interface AddLineUseCase {

    ChangedLine add(AddLineCmd cmd);
}
