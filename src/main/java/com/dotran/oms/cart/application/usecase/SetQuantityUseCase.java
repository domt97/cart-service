package com.dotran.oms.cart.application.usecase;

import com.dotran.oms.cart.application.command.SetQuantityCmd;
import com.dotran.oms.cart.application.dto.ChangedLine;

public interface SetQuantityUseCase {

    ChangedLine set(SetQuantityCmd cmd);
}
