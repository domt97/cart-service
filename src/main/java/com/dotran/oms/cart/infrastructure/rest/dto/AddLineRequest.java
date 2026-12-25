package com.dotran.oms.cart.infrastructure.rest.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;

/** Raw values: the mapper reports every wrong one in one answer. {@code quantity} as a node, or Jackson would take 1.5 as 1. */
public record AddLineRequest(
        @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) String merchantId,
        @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) String storeId,
        @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) String productId,
        @Schema(description = "1 to 100 characters", requiredMode = Schema.RequiredMode.REQUIRED) String sku,
        @Schema(type = "integer", minimum = "1", maximum = "99", requiredMode = Schema.RequiredMode.REQUIRED)
        JsonNode quantity) {

    @Override
    public String toString() {
        return "AddLineRequest[redacted]";
    }
}
