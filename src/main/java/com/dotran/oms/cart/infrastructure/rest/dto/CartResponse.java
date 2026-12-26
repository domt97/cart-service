package com.dotran.oms.cart.infrastructure.rest.dto;

import com.dotran.oms.cart.domain.model.CartStatus;
import com.dotran.oms.cart.domain.model.LineFlag;
import com.dotran.oms.cart.domain.model.StoreFlag;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The cart page: the short form and the items by store. Its fields are explained in oms-workspace {@code integration.md}. */
public record CartResponse(UUID customerId, UUID cartId, CartStatus status, Long version, int itemCount, int lineCount, List<Store> stores,
                           BigDecimal total, String currency, boolean checkoutBlocked, String pricesDigest,
                           ClosedCart closedCart) {

    public record Store(UUID merchantId, UUID storeId, String storeName, Set<StoreFlag> flags, boolean blocked,
                        String currency, BigDecimal subtotal, List<Line> lines) {

        @Override
        public String toString() {
            return "Store[redacted]";
        }
    }

    public record Line(UUID lineId, UUID productId, String sku, String productName, String skuName, String thumbnailUrl,
                       int quantity, String note, BigDecimal price, String currency, BigDecimal lineTotal, BigDecimal priceWhenAdded,
                       Integer availableQuantity, Set<LineFlag> flags, boolean blocked) {

        @Override
        public String toString() {
            return "Line[redacted]";
        }
    }

    public record ClosedCart(UUID cartId, Instant closedAt, int itemCount) {
    }
}
