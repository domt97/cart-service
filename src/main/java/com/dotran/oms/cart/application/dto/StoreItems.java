package com.dotran.oms.cart.application.dto;

import com.dotran.oms.cart.domain.model.SkuCode;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.List;

/** The items of one store to ask another service about. */
public record StoreItems(MerchantId merchantId, StoreId storeId, List<SkuCode> skus) {
}
