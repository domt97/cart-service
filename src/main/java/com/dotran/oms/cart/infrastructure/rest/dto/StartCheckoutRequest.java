package com.dotran.oms.cart.infrastructure.rest.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** The cart, version and prices the page shows, and what was typed. Personal data: never logged. */
public record StartCheckoutRequest(
        @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) String cartId,
        @Schema(type = "integer", format = "int64", requiredMode = Schema.RequiredMode.REQUIRED) JsonNode version,
        @Schema(nullable = true, description = "As the cart page gave it; null when it gave none") String pricesDigest,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Delivery delivery,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "One for each store of the cart") List<Quote> quotes) {

    public record Delivery(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Address address,
            @Schema(maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED) String recipientName,
            @Schema(maxLength = 32, requiredMode = Schema.RequiredMode.REQUIRED) String phone) {

        @Override
        public String toString() {
            return "Delivery[redacted]";
        }
    }

    public record Address(
            @Schema(maxLength = 255, requiredMode = Schema.RequiredMode.REQUIRED) String line1,
            @Schema(maxLength = 255) String line2,
            @Schema(maxLength = 100) String ward,
            @Schema(maxLength = 100) String district,
            @Schema(maxLength = 100, requiredMode = Schema.RequiredMode.REQUIRED) String city,
            @Schema(pattern = "[A-Z]{2}", requiredMode = Schema.RequiredMode.REQUIRED) String country,
            @Schema(maxLength = 20) String postalCode) {

        @Override
        public String toString() {
            return "Address[redacted]";
        }
    }

    public record Quote(
            @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) String storeId,
            @Schema(format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED) String quoteId) {
    }

    @Override
    public String toString() {
        return "StartCheckoutRequest[redacted]";
    }
}
