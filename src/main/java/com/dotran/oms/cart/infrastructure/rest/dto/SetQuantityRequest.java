package com.dotran.oms.cart.infrastructure.rest.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;

public record SetQuantityRequest(
        @Schema(type = "integer", minimum = "1", maximum = "99", requiredMode = Schema.RequiredMode.REQUIRED)
        JsonNode quantity,
        @Schema(type = "string", maxLength = 100, nullable = true, description = "Absent keeps the note; null or blank removes it")
        JsonNode note) {

    @Override
    public String toString() {
        return "SetQuantityRequest[redacted]";
    }
}
