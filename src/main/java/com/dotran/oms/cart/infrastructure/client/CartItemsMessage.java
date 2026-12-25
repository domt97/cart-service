package com.dotran.oms.cart.infrastructure.client;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** {@code cart-items} of stores-service as cart-service reads it (oms-workspace {@code integration.md}). Any field can be null. */
final class CartItemsMessage {

    private CartItemsMessage() {
    }

    record Request(List<Store> stores) {

        record Store(UUID merchantId, UUID storeId, List<String> skus) {

            @Override
            public String toString() {
                return "redacted";
            }
        }
    }

    record Response(List<Store> stores) {

        record Store(UUID storeId, Boolean found, String name, String merchantStatus, String currency, Boolean open,
                     List<String> reasons, List<Sku> skus) {

            @Override
            public String toString() {
                return "redacted";
            }
        }

        record Sku(String sku, Boolean found, UUID productId, String productName, String skuName, String thumbnailUrl,
                   BigDecimal price, String currency, String status, String productStatus) {

            @Override
            public String toString() {
                return "redacted";
            }
        }
    }
}
