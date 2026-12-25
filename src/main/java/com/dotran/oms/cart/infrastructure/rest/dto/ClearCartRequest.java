package com.dotran.oms.cart.infrastructure.rest.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;

/** The cart and version the page shows. */
public record ClearCartRequest(
        @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) String cartId,
        @Schema(type = "integer", format = "int64", requiredMode = Schema.RequiredMode.REQUIRED) JsonNode version) {
}
